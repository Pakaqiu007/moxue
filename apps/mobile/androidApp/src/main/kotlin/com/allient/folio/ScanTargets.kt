package com.allient.folio

import android.graphics.BitmapFactory
import android.graphics.RectF
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.util.concurrent.TimeUnit
import org.json.JSONArray

/** Coordinates stay in the preview's frame until StudyCrop validates the live page. */
internal data class ScanTarget(val label:String, val rect:RectF, val priority:Int) {
    fun box() = jo("x" to rect.left,"y" to rect.top,"width" to rect.width(),"height" to rect.height())
}

private val delimiter = Regex("是指|定义为|称为|叫做|等于|包括|答案|[=＝:：是为]")
private val term = Regex("[a-zA-Z][a-zA-Z0-9]{3,}|[一-龥]{2,}")
internal fun locateTargets(jpeg:String):List<ScanTarget> {
    val bytes = jpeg.substringAfter(',').bytes64()
    val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
    val w = bitmap.width.toFloat()
    val h = bitmap.height.toFloat()
    val ocr = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    val task = ocr.process(InputImage.fromBitmap(bitmap,0))
    val text = try { Tasks.await(task,5,TimeUnit.SECONDS) }
    finally {
        if (task.isComplete) { bitmap.recycle(); ocr.close() }
        else task.addOnCompleteListener { bitmap.recycle(); ocr.close() }
    }
    val found = mutableListOf<ScanTarget>()
    for (line in text.textBlocks.flatMap { it.lines }) {
        val r = line.boundingBox ?: continue
        val s = line.text
        if (s.length < 3 || r.height() < 7 || r.height() > h*.45f) continue
        val cut = delimiter.find(s)
        val tail = cut?.let { s.substring(it.range.last+1).trimStart(' ',':','：').substringBefore('，')
            .substringBefore('。').substringBefore('；').trim().take(16) }.orEmpty()
        val answer = tail.ifEmpty {
            term.findAll(s).maxByOrNull { it.value.length }?.value?.takeLast(6).orEmpty()
        }
        if (answer.isEmpty() || answer.none { it.isLetterOrDigit() }) continue
        val start = s.indexOf(answer,if(tail.isEmpty()) 0 else cut!!.range.last+1)
        if(start < 0) continue
        // Prefer actual glyph boxes. Some recognizers only return a line box.
        val symbols = line.elements.flatMap { it.symbols }
        val glyphs = if(symbols.joinToString("") { it.text } == s.replace(" ","")) {
            val first = s.take(start).count { it != ' ' }
            symbols.drop(first).take(answer.count { it != ' ' }).mapNotNull { it.boundingBox }
        } else emptyList()
        val left = glyphs.minOfOrNull { it.left }?.toFloat() ?: (r.left+r.width()*start.toFloat()/s.length)
        val right = glyphs.maxOfOrNull { it.right }?.toFloat() ?: (r.left+r.width()*(start+answer.length).toFloat()/s.length)
        val pad = maxOf(2f,r.height()*.08f)
        val rect = RectF((left-pad)/w,(r.top-pad)/h,(right+pad)/w,(r.bottom+pad)/h)
        if (!rect.intersect(0f,0f,1f,1f) || rect.width()<.005f || rect.height()<.005f) continue
        if(found.any { RectF.intersects(it.rect,rect) }) continue
        found.add(ScanTarget(answer,rect,if(tail.isNotEmpty()) 2 else if(s.length>answer.length) 1 else 0))
    }
    return found.sortedByDescending { it.priority }.take(32)
}

internal fun List<ScanTarget>.localBoxes() = JSONArray(take(12).map { it.box() })
