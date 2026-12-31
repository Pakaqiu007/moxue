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
internal fun connect(url:String,token:String="",body:String?=null,form:Boolean=false):HttpsURLConnection {
    val target=URL(url)
    require(target.protocol=="https" && target.host.isNotBlank() && target.userInfo==null && target.query==null && target.ref==null)
    return (target.openConnection() as HttpsURLConnection).apply {
        instanceFollowRedirects=false
        connectTimeout=18000; readTimeout=90000; useCaches=false
        if(token.isNotBlank())setRequestProperty("Authorization","Bearer $token")
        if(body!=null){
            doOutput=true; requestMethod="POST"
            setRequestProperty("Content-Type",if(form)"application/x-www-form-urlencoded" else "application/json")
            outputStream.use { it.write(body.toByteArray()) }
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
internal fun JSONObject.publicProfile()=jo("model" to optString("model"),"vision" to optBoolean("vision"),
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
                    ?: (source=="DeepSeek" && id=="deepseek-flash")),
                "levels" to (it.optJSONObject("effort")?.optJSONArray("supported_levels")?:it.optJSONArray("supported_reasoning_levels")),
                "context" to it.optInt("context_window"))
        }
    }
    override fun stream(input:JSONObject,delta:(String)->Unit){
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
        cfg.optString("effort").takeIf{it.isNotBlank()}?.let {
            if(responses)body.put("reasoning",jo("effort" to it))else body.put("reasoning_effort",it)
        }
        if(cfg.optBoolean("tools") && !input.optBoolean("textOnly")){
            fun tool(name:String,description:String,properties:JSONObject,required:JSONArray)=
                jo("name" to name,"description" to description,"parameters" to jo("type" to "object","properties" to properties,"required" to required,"additionalProperties" to false))
            val widget=tool("show_widget","Render one teaching widget. Pass widget JSON as spec string.",
                jo("spec" to jo("type" to "string")),JSONArray().put("spec"))
            val tools=JSONArray().put(if(responses)widget.put("type","function")else jo("type" to "function","function" to widget))
            if(input.optBoolean("allowActions")){
                val boxProperties=jo("x" to jo("type" to "number"),"y" to jo("type" to "number"),
                    "width" to jo("type" to "number"),"height" to jo("type" to "number"),"reason" to jo("type" to "string"))
                val boxSchema=jo("type" to "array","maxItems" to 24,"items" to jo("type" to "object",
                    "properties" to boxProperties,"required" to JSONArray().put("x").put("y").put("width").put("height"),
                    "additionalProperties" to false))
                val action=tool("create_study_covers","Create spaced-repetition cover boxes over important text on the current page. Use normalized page coordinates. Only call this when the user explicitly asks to mark content for memorization.",
                    jo("title" to jo("type" to "string"),"boxes" to boxSchema),
                    JSONArray().put("boxes"))
                tools.put(if(responses)action.put("type","function")else jo("type" to "function","function" to action))
            }
            body.put("tools",tools)
        }
        val token=bearer()
        if(stopped)return
        val url=base+if(responses)"/responses" else "/chat/completions"
        val http=connect(url,token,body.toString())
        connection=http
        val calls=mutableMapOf<Int,Pair<String,StringBuilder>>()
        var total=0
        var done=false
        try{
            http.ok()
            http.inputStream.bufferedReader().use { reader->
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
                        "response.output_item.added"->{
                            val item=event.optJSONObject("item")
                            if(item?.optString("type")=="function_call") calls[event.optInt("output_index")]=item.optString("name","show_widget") to StringBuilder()
                        }
                        "response.function_call_arguments.delta"->calls.getOrPut(event.optInt("output_index")){"show_widget" to StringBuilder()}.second.append(event.getString("delta"))
                        "response.completed"->{done=true;break}
                        "response.incomplete","response.failed","error"->throw ModelFailure("生成未完成，请重试")
                    } else {
                        val choice=event.optJSONArray("choices")?.optJSONObject(0)?:continue
                        val part=choice.optJSONObject("delta")?:continue
                        if(!part.isNull("content"))delta(part.getString("content"))
                        part.optJSONArray("tool_calls")?.items()?.forEach { call->
                            val fn=call.getJSONObject("function")
                            val entry=calls.getOrPut(call.optInt("index")){fn.optString("name","show_widget") to StringBuilder()}
                            entry.second.append(fn.optString("arguments"))
                        }
                    }
                }
            }
            if(!done&&!stopped)throw ModelFailure("流意外中断")
            calls.values.forEach { (name,args) ->
                val data=JSONObject(args.toString())
                if(name=="show_widget") delta("\n"+fence+"widget\n"+data.getString("spec")+"\n"+fence+"\n")
                if(name=="create_study_covers") delta("\n"+fence+"action\n"+data.put("type","create_study_covers").toString()+"\n"+fence+"\n")
            }
        }finally{http.disconnect();connection=null}
    }
    private val fence=96.toChar().toString().repeat(3)
}
