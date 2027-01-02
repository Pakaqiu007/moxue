package com.allient.folio

import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

// One explicitly confirmed illustration. Never borrow a login, a compatible-provider
// token or a note attachment. No implicit retries on a potentially billable request.
internal const val lessonImageModel = "gpt-image-2.5-flare"
internal fun JSONObject.canDrawIllustration(): Boolean =
    optBoolean("imageGeneration") && optString("source") == "OpenAI" &&
        optString("base").trimEnd('/') == publicBase && optString("key").isNotBlank()

internal data class IllustrationDraft(val ticket:String, val prompt:String)

internal class ImageTeacher(private val cfg:JSONObject) {
    @Volatile private var active:HttpsURLConnection?=null
    @Volatile private var stopped=false

    fun stop(){stopped=true;active?.disconnect()}

    internal fun body(prompt:String):JSONObject {
        require(cfg.canDrawIllustration() && prompt.isNotBlank() && prompt.length<=4000)
        return jo("model" to lessonImageModel, "prompt" to prompt, "size" to "1024x1024",
            "quality" to "medium", "n" to 1)
    }

    fun generate(prompt:String):String {
        val payload=body(prompt).toString()
        val http=connect("$publicBase/images/generations",cfg.getString("key"),payload,onOpen={
            active=it
            check(!stopped)
            it.readTimeout=180000
            it.setFixedLengthStreamingMode(payload.toByteArray().size)
        })
        try {
            if(http.responseCode !in 200..299) throw ModelFailure(when(http.responseCode){
                401,403 -> "插画服务未授权，请核对 OpenAI API 权限"
                429 -> "插画服务暂时不可用，请核对额度或稍后再试"
                else -> "未能生成插画，请检查模型权限与图片描述"
            })
            val data=ByteArrayOutputStream()
            http.inputStream.use { stream ->
                val buf=ByteArray(16384)
                while(true){
                    val count=stream.read(buf)
                    if(count<0)break
                    check(!stopped && data.size()+count<=12_000_000)
                    data.write(buf,0,count)
                }
            }
            return decode(JSONObject(data.toString("UTF-8")))
        } finally { active=null;http.disconnect() }
    }

    internal fun decode(reply:JSONObject):String {
        val data=reply.getJSONArray("data")
        require(data.length()==1)
        val raw=data.getJSONObject(0).getString("b64_json")
        require(raw.length in 32..11_000_000)
        val bytes=raw.bytes64()
        val opts=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
        require(opts.outWidth in 1..2048 && opts.outHeight in 1..2048 &&
            opts.outMimeType in setOf("image/jpeg","image/png","image/webp"))
        return requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size)).forChat(96)
    }
}
