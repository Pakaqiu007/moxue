package com.allient.folio

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.IOException
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONObject

internal fun jo(vararg fields: Pair<String,Any?>) = JSONObject().apply { fields.forEach { put(it.first,it.second) } }
internal fun JSONArray.items() = (0 until length()).mapNotNull { optJSONObject(it) }
internal fun ByteArray.b64() = Base64.encodeToString(this,Base64.NO_WRAP)
internal fun String.bytes64() = Base64.decode(this,Base64.DEFAULT)

internal class InkVault(context:Context) {
    private val prefs=context.getSharedPreferences("mo-secure",Context.MODE_PRIVATE)
    private val key by lazy {
        val store=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey("mo-v1",null) as? SecretKey ?: KeyGenerator.getInstance("AES","AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("mo-v1",KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
            generateKey()
        }
    }
    fun read(id:String):JSONObject {
        val data=prefs.getString(id,null)?.bytes64()?:return JSONObject()
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,data.copyOf(12)))
            updateAAD(id.toByteArray())
            JSONObject(String(doFinal(data,12,data.size-12),Charsets.UTF_8))
        }
    }
    fun write(id:String,value:JSONObject){
        val data=Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE,key)
            updateAAD(id.toByteArray())
            iv+doFinal(value.toString().toByteArray())
        }
        check(prefs.edit().putString(id,data.b64()).commit())
    }
}

internal class ModelFailure(val reason:String):IOException()
internal fun connect(url:String,token:String="",body:String?=null,form:Boolean=false,
                     onOpen:(HttpsURLConnection)->Unit={}):HttpsURLConnection {
    val target=URL(url)
    require(target.protocol=="https" && target.host.isNotBlank() && target.userInfo==null && target.query==null && target.ref==null)
    return (target.openConnection() as HttpsURLConnection).apply {
        instanceFollowRedirects=false
        connectTimeout=18000; readTimeout=90000; useCaches=false
        if(token.isNotBlank())setRequestProperty("Authorization","Bearer $token")
        if(body!=null){
            doOutput=true; requestMethod="POST"
            setRequestProperty("Content-Type",if(form)"application/x-www-form-urlencoded" else "application/json")
            try {
                onOpen(this)
                outputStream.use { it.write(body.toByteArray()) }
            } catch (e:Exception) {
                disconnect()
                throw e
            }
        }
    }
}
internal fun HttpsURLConnection.ok(){
    if(responseCode !in 200..299)throw ModelFailure("HTTP $responseCode · 请检查模型、凭据、额度和参数")
}
internal fun HttpsURLConnection.result():JSONObject=try {
    ok()
    inputStream.bufferedReader().use { JSONObject(it.readText()) }
}finally{disconnect()}

internal val sources=listOf("DeepSeek","OpenAI","ChatGPT","兼容接口")
internal const val publicBase="https://api.openai.com/v1"
internal fun profileFor(source:String)=jo("source" to source,
    "base" to when(source){"DeepSeek"->"https://api.deepseek.com";"兼容接口"->"";else->publicBase},
    "model" to if(source=="DeepSeek")"deepseek-flash" else "",
    "limit" to 24000,"vision" to (source=="DeepSeek"))
internal fun JSONObject.acceptsCoachImages() = optBoolean("vision") &&
    !(optString("source") == "DeepSeek" && optString("model").trim() == "deepseek-v4-pro")
internal fun JSONObject.publicProfile()=jo("model" to optString("model"),"vision" to acceptsCoachImages(),
    "ready" to (optString("model").isNotBlank() && (optString("key").isNotBlank()||optString("account").isNotBlank())))

internal interface TeachingProvider {
    fun models():List<JSONObject>
    fun stream(input:JSONObject,delta:(String)->Unit)
    fun stop()
}
internal class RemoteTeacher(private val cfg:JSONObject,private val vault:InkVault):TeachingProvider {
    private val source=cfg.getString("source")
    private val plan=source=="ChatGPT"
    private val responses=plan||source=="OpenAI"
    private val base=if(plan)publicBase else cfg.getString("base").trimEnd('/')
    @Volatile private var connection:HttpsURLConnection?=null
    @Volatile private var stopped=false
    override fun stop(){stopped=true;connection?.disconnect()}
    private fun bearer()=if(plan) ChatLogin(vault).token(cfg.getString("account")) else cfg.getString("key")
    override fun models():List<JSONObject>{
        val list=connect("$base/models",bearer()).result().getJSONArray(if(plan)"models" else "data")
        return list.items().filter { !plan||it.optString("visibility")=="list" }.map {
            val id=it.getString(if(plan)"slug" else "id")
            jo("model" to id,"label" to it.optString("display_name",it.optString("name",id)),
                "vision" to (it.optJSONArray("input_modalities")?.toString()?.contains("\"image\"")
                    ?: (source=="DeepSeek" && id in setOf("deepseek-flash","deepseek-v4-flash","deepseek-v4-flash-vision-exp"))),
                "levels" to (it.optJSONObject("effort")?.optJSONArray("supported_levels")?:it.optJSONArray("supported_reasoning_levels")),
                "context" to it.optInt("context_window"))
        }
    }
    internal fun requestBody(input:JSONObject):JSONObject {
        val body=jo("stream" to true,"model" to cfg.getString("model"))
        val msgs=JSONArray()
        if(responses)body.put("store",false).put("instructions",input.getString("system"))
        else msgs.put(jo("role" to "system","content" to input.getString("system")))
        var remaining=cfg.optInt("limit",24000).coerceIn(1000,200000)
        val history=input.getJSONArray("messages").items()
        val selected=mutableListOf<JSONObject>()
        for(m in history.asReversed()){
            val s=m.getString("content")
            if(s.length>remaining&&selected.isNotEmpty())break
            if(s.length>remaining && input.optBoolean("inkCoach")) throw CoachFailure(InkError.INPUT_LIMIT)
            if(s.length>remaining)throw ModelFailure("提问超出上下文字符上限")
            remaining-=s.length
            require(m.getString("role") in listOf("user","assistant"))
            selected.add(m)
        }
        selected.reversed().forEach { msgs.put(it) }
        val image=input.optString("image")
        if(image.isNotEmpty()){
            require(cfg.optBoolean("vision")&&image.startsWith("data:image/"))
            val m=selected.first()
            val text=jo("type" to if(responses)"input_text" else "text","text" to m.getString("content"))
            val img=if(responses)jo("type" to "input_image","image_url" to image) else jo("type" to "image_url","image_url" to jo("url" to image))
            m.put("content",JSONArray().put(text).put(img))
        }
        body.put(if(responses)"input" else "messages",msgs)
        if (source=="DeepSeek" && input.optBoolean("studyScan")) {
            body.put("thinking",jo("type" to "disabled"))
                .put("response_format",jo("type" to "json_object"))
                .put("max_tokens",if (input.optBoolean("inkCoach")) 4096 else 1500)
        } else cfg.optString("effort").takeIf{it.isNotBlank()}?.let {
            if(responses)body.put("reasoning",jo("effort" to it))else body.put("reasoning_effort",it)
        }
        if(cfg.optBoolean("tools") && !input.optBoolean("textOnly")){
            val fn=jo("name" to "show_widget","description" to "Render one teaching widget. Pass widget JSON as spec string.",
                "parameters" to jo("type" to "object","properties" to jo("spec" to jo("type" to "string")),"required" to JSONArray().put("spec"),"additionalProperties" to false))
            body.put("tools",JSONArray().put(if(responses)fn.put("type","function")else jo("type" to "function","function" to fn)))
        }
        return body
    }
    override fun stream(input:JSONObject,delta:(String)->Unit) = stream(input,{},delta)

    internal fun stream(input:JSONObject,dispatch:()->Unit,delta:(String)->Unit){
        val coach=input.optBoolean("inkCoach")
        val body=requestBody(input)
        if(stopped)return
        val token=bearer()
        if(stopped)return
        val url=base+if(responses)"/responses" else "/chat/completions"
        val payload = body.toString()
        val http=connect(url,token,payload,onOpen={
            connection=it
            if(stopped)throw IOException("cancelled")
            if(coach) {
                // Never let the HTTP implementation buffer and replay a submitted image.
                it.setFixedLengthStreamingMode(payload.toByteArray().size)
                it.connect()
                dispatch()
            }
        })
        try{
            if(coach){
                when (http.responseCode) {
                    in 200..299 -> Unit
                    408,504 -> throw CoachFailure(InkError.TIMEOUT)
                    429,in 500..599 -> throw CoachFailure(InkError.PROVIDER_BUSY)
                    else -> throw CoachFailure(InkError.PROVIDER_CONFIG)
                }
                http.inputStream.bufferedReader().use { reader -> delta(CoachWire.read(reader,responses)) }
                return
            }
            http.ok()
            http.inputStream.bufferedReader().use { reader -> readEvents(reader,delta) }
        }finally{http.disconnect();connection=null}
    }

    internal fun readEvents(reader:java.io.BufferedReader,delta:(String)->Unit) {
        val calls=mutableMapOf<Int,StringBuilder>()
        var total=0
        var done=false
        while(!stopped){
            val line=reader.readLine()?:break
            if(!line.startsWith("data:"))continue
            val data=line.substring(5).trim()
            if(data=="[DONE]"){done=!responses;break}
            if(data.isEmpty())continue
            total+=data.length
            if(total>4_000_000)throw ModelFailure("响应过长，已停止")
            val event=JSONObject(data)
            if(event.has("error"))throw ModelFailure("服务端返回错误")
            if(responses)when(event.optString("type")){
                "response.output_text.delta","response.refusal.delta"->delta(event.getString("delta"))
                "response.function_call_arguments.delta"->calls.getOrPut(event.optInt("output_index")){StringBuilder()}.append(event.getString("delta"))
                "response.completed"->{done=true;break}
                "response.incomplete","response.failed","error"->throw ModelFailure("生成未完成，请重试")
            } else {
                val choice=event.optJSONArray("choices")?.optJSONObject(0)?:continue
                val part=choice.optJSONObject("delta")
                if(part!=null&&!part.isNull("content"))delta(part.getString("content"))
                part?.optJSONArray("tool_calls")?.items()?.forEach { call->
                    val fn=call.getJSONObject("function")
                    calls.getOrPut(call.optInt("index")){StringBuilder()}.append(fn.optString("arguments"))
                }
                // Some compatible endpoints keep the connection open after the final choice.
                when(choice.optString("finish_reason")) {
                    "stop","tool_calls"->{done=true;break}
                    "length"->throw ModelFailure("模型输出达到长度限制，请减少本次内容后重试")
                    "content_filter"->throw ModelFailure("模型未能返回完整内容")
                }
            }
        }
        if(!done&&!stopped)throw ModelFailure("流意外中断")
        calls.values.forEach { delta("\n"+fence+"widget\n"+JSONObject(it.toString()).getString("spec")+"\n"+fence+"\n") }
    }
    private val fence=96.toChar().toString().repeat(3)
}
