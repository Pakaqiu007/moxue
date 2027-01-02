package com.allient.folio

import android.graphics.BitmapFactory
import android.util.AtomicFile
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Called only on historyIO. A session holds an opaque handle, never a data URL. */
internal class QuestionPictures(private val dir:File) {
    private val handle = Regex("[0-9a-f]{32}")
    private val prefix = "data:image/jpeg;base64,"
    private fun file(id:String):AtomicFile {
        require(handle.matches(id))
        return AtomicFile(File(dir,"$id.jpg"))
    }

    fun referenced(sessions:JSONArray):Set<String> = buildSet {
        for (session in sessions.items()) for (m in session.optJSONArray("messages")?.items().orEmpty()) {
            val id=m.optString("pictureId")
            val isQuestion=m.optString("role")=="user" && m.optBoolean("attached")
            val isIllustration=m.optString("role")=="assistant" && m.optBoolean("illustration")
            if((isQuestion||isIllustration)&&handle.matches(id))add(id)
        }
    }

    fun put(picture:JSONObject, referenced:Set<String>) {
        val id=picture.getString("id")
        require(id in referenced)
        val src=picture.getString("src")
        require(src.startsWith(prefix) && src.length<=6_000_000)
        val bytes=src.substring(prefix.length).bytes64()
        val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
        require(opts.outMimeType=="image/jpeg" && opts.outWidth in 1..3200 && opts.outHeight in 1..3200)
        val dst=file(id)
        check(!dst.baseFile.exists())
        val stream=dst.startWrite()
        try { stream.write(bytes);dst.finishWrite(stream) }
        catch(e:Exception) { dst.failWrite(stream);throw e }
    }

    fun read(id:String):String? {
        if(!handle.matches(id)) return null
        val picture=file(id)
        if(picture.baseFile.length() !in 1..4_500_000L) return null
        return prefix+picture.readFully().b64()
    }

    fun retain(ids:Set<String>) {
        dir.listFiles()?.forEach {
            if(it.extension=="jpg" && handle.matches(it.nameWithoutExtension) && it.nameWithoutExtension !in ids)
                file(it.nameWithoutExtension).delete()
        }
    }
}
