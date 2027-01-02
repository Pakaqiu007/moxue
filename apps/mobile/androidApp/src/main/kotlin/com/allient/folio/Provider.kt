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

/**
 * User-selectable thinking / reasoning effort presets persisted in profile JSON under `"effort"`.
 * Backward-compatible: blank / unknown values default to [Auto].
 */
internal enum class ThinkingEffort(val key: String, val label: String) {
    Auto("auto", "自动"),
    Off("off", "关闭"),
    Low("low", "低"),
    Medium("medium", "中"),
    High("high", "高");

    companion object {
        const val CONFIG_KEY = "effort"
        const val AUTO = "auto"
        const val OFF = "off"
        const val LOW = "low"
        const val MEDIUM = "medium"
        const val HIGH = "high"

        fun fromRaw(raw: String?): ThinkingEffort {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return when (clean) {
                "", "auto", "default" -> Auto
                "off", "none", "disabled", "false", "0" -> Off
                "low", "minimal" -> Low
                "medium", "med", "mid" -> Medium
                "high", "xhigh", "max" -> High
                else -> Auto
            }
        }

        /**
         * Resolves the effective effort (`"off"`, `"low"`, `"medium"`, `"high"`) for a request.
         * Under [Auto]: `CHECK`, `NEXT_STEP` and `SOLVE` use `"medium"` for thorough arithmetic verification,
         * while quick scans / `HINT` / `VISUAL` use `"off"` for low latency.
         */
        fun resolveEffective(raw: String?, inkCoach: Boolean, coachAction: String): String {
            val preset = fromRaw(raw)
            if (preset != Auto) return preset.key
            val action = coachAction.trim().uppercase()
            if (inkCoach && (action == InkAction.CHECK.name || action == InkAction.SOLVE.name || action == InkAction.NEXT_STEP.name)) {
                return MEDIUM
            }
            return OFF
        }

        /**
         * Pure-Kotlin provider request parameter plan (unit-testable on JVM without Android JSONObject stubs).
         */
        data class ProviderThinkingPlan(
            val deepseekThinking: String? = null, // "enabled" | "disabled" | null
            val responsesEffort: String? = null,  // "low" | "medium" | "high" | custom | null
            val chatReasoningEffort: String? = null,
            val maxTokens: Int? = null,
            val temperature: Double? = null,
            val jsonObjectResponse: Boolean = false,
        )

        fun planForProvider(
            source: String,
            model: String,
            rawEffort: String?,
            inkCoach: Boolean,
            studyScan: Boolean,
            coachAction: String,
            stripThinkingParams: Boolean = false,
        ): ProviderThinkingPlan {
            val responses = source == "ChatGPT" || source == "OpenAI"
            val trimmed = rawEffort?.trim().orEmpty()
            val preset = fromRaw(trimmed)
            val customEffort = trimmed.takeIf {
                it.isNotBlank() && it.lowercase() !in setOf("auto", "default", "off", "none", "disabled", "false", "0", "low", "minimal", "medium", "med", "mid", "high", "xhigh", "max")
            }
            val effectiveEffort = customEffort ?: resolveEffective(trimmed, inkCoach, coachAction)
            val thinkingEnabled = !stripThinkingParams && effectiveEffort != OFF
            val modelId = model.lowercase()
            val isReasoningModel = modelId.contains("reasoner") || modelId.contains("thinking") ||
                Regex("""(^|[/:\-_])(o1|o3|o4|gpt-5|r1)($|[/:\-_])""").containsMatchIn(modelId)

            if (source == "DeepSeek") {
                if (studyScan || inkCoach) {
                    return if (thinkingEnabled && inkCoach) {
                        ProviderThinkingPlan(
                            deepseekThinking = "enabled",
                            maxTokens = 8192,
                            jsonObjectResponse = true,
                        )
                    } else {
                        ProviderThinkingPlan(
                            deepseekThinking = if (!stripThinkingParams) "disabled" else null,
                            maxTokens = if (inkCoach) 4096 else 1500,
                            temperature = if (inkCoach && !isReasoningModel) 0.0 else null,
                            jsonObjectResponse = true,
                        )
                    }
                }
                if (!stripThinkingParams) {
                    // DeepSeek's chat endpoint enables thinking by default. Use the
                    // requested level for chat; a quick scan always goes through the branch above.
                    return when {
                        preset == Off -> ProviderThinkingPlan(deepseekThinking = "disabled")
                        preset == Auto && customEffort == null -> ProviderThinkingPlan()
                        else -> ProviderThinkingPlan(chatReasoningEffort = when {
                            trimmed.equals("max", ignoreCase = true) -> "max"
                            effectiveEffort == MEDIUM -> HIGH
                            else -> effectiveEffort
                        })
                    }
                }
                return ProviderThinkingPlan()
            }
            if (responses) {
                val sendEffort = thinkingEnabled && (preset != Auto || customEffort != null || isReasoningModel)
                return ProviderThinkingPlan(responsesEffort = if (sendEffort) effectiveEffort else null)
            }
            val sendEffort = thinkingEnabled && (preset != Auto || customEffort != null || isReasoningModel)
            return if (sendEffort) {
                ProviderThinkingPlan(chatReasoningEffort = effectiveEffort)
            } else {
                ProviderThinkingPlan(temperature = if (inkCoach && !isReasoningModel) 0.0 else null)
            }
        }

        fun isUnsupportedThinkingError(code: Int, errorBody: String): Boolean {
            if (code != 400 && code != 422) return false
            val lower = errorBody.lowercase()
            return ("reasoning" in lower || "thinking" in lower) &&
                listOf("unsupported","not supported","does not support","unknown","unrecognized",
                    "invalid","not allowed","不支持","未知参数").any { it in lower }
        }

        /** Reads the normalized preset from a model profile JSON. */
        fun readFromProfile(cfg: JSONObject?): ThinkingEffort =
            fromRaw(cfg?.optString(CONFIG_KEY, AUTO))

        /** Updates the active model profile in [InkVault] with [preset] (call on Dispatchers.IO). */
        fun saveToCurrentProfile(vault: InkVault, preset: ThinkingEffort): JSONObject {
            val source = vault.read("current").optString("source", "DeepSeek")
            val existing = vault.read("profile-$source").takeIf { it.has("source") } ?: profileFor(source)
            val updated = JSONObject(existing.toString()).put(CONFIG_KEY, preset.key)
            vault.write("profile-$source", updated)
            return updated
        }

        /** Reads the current active model profile's preset from [InkVault] (call on Dispatchers.IO). */
        fun readFromCurrentProfile(vault: InkVault): ThinkingEffort {
            val source = vault.read("current").optString("source", "DeepSeek")
            val existing = vault.read("profile-$source").takeIf { it.has("source") } ?: profileFor(source)
            return readFromProfile(existing)
        }
    }
}

internal fun profileFor(source:String)=jo("source" to source,
    "base" to when(source){"DeepSeek"->"https://api.deepseek.com";"兼容接口"->"";else->publicBase},
    "model" to if(source=="DeepSeek")"deepseek-flash" else "",
    "limit" to 24000,"vision" to (source=="DeepSeek"),"effort" to ThinkingEffort.AUTO)
internal fun JSONObject.acceptsCoachImages() = optBoolean("vision") &&
    !(optString("source") == "DeepSeek" && optString("model").trim() == "deepseek-v4-pro")
internal fun JSONObject.publicProfile()=jo("model" to optString("model"),"vision" to acceptsCoachImages(),
    "imageGeneration" to canDrawIllustration(),
    "ready" to (optString("model").isNotBlank() && (optString("key").isNotBlank()||optString("account").isNotBlank())))

internal interface TeachingProvider {
    fun models():List<JSONObject>
    fun stream(input:JSONObject,delta:(String)->Unit)
    fun stop()
}
internal class RemoteTeacher(private val cfg:JSONObject,private val vault:InkVault?,
                             private val allowParameterRetry: Boolean = true,
                             private val coachFinish: ((String, Int) -> Unit)? = null):TeachingProvider {
    private val source=cfg.getString("source")
    private val plan=source=="ChatGPT"
    private val responses=plan||source=="OpenAI"
    private val base=if(plan)publicBase else cfg.getString("base").trimEnd('/')
    @Volatile private var connection:HttpsURLConnection?=null
    @Volatile private var stopped=false
    override fun stop(){stopped=true;connection?.disconnect()}
    private fun bearer()=if(plan) ChatLogin(requireNotNull(vault)).token(cfg.getString("account")) else cfg.getString("key")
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
    internal fun requestBody(input:JSONObject, stripThinkingParams: Boolean = false):JSONObject {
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
            // Adding the image turns content into an array. Never mutate the
            // stored dialogue: a parameter retry must rebuild the same prompt exactly once.
            selected.add(if (selected.isEmpty() && input.optString("image").isNotEmpty())
                JSONObject(m, m.keys().asSequence().toList().toTypedArray()) else m)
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
        val plan = ThinkingEffort.planForProvider(
            source = source,
            model = cfg.optString("model"),
            rawEffort = cfg.optString(ThinkingEffort.CONFIG_KEY),
            inkCoach = input.optBoolean("inkCoach"),
            studyScan = input.optBoolean("studyScan"),
            coachAction = input.optString("coachAction"),
            stripThinkingParams = stripThinkingParams,
        )
        plan.deepseekThinking?.let { body.put("thinking", jo("type" to it)) }
        if (plan.jsonObjectResponse) body.put("response_format", jo("type" to "json_object"))
        plan.maxTokens?.let { body.put("max_tokens", it) }
        plan.responsesEffort?.let { body.put("reasoning", jo("effort" to it)) }
        plan.chatReasoningEffort?.let { body.put("reasoning_effort", it) }
        plan.temperature?.let { body.put("temperature", it) }
        if(cfg.optBoolean("tools") && !input.optBoolean("textOnly")){
            val fn=jo("name" to "show_widget","description" to "Render one teaching widget. Pass widget JSON as spec string.",
                "parameters" to jo("type" to "object","properties" to jo("spec" to jo("type" to "string")),"required" to JSONArray().put("spec"),"additionalProperties" to false))
            body.put("tools",JSONArray().put(if(responses)fn.put("type","function")else jo("type" to "function","function" to fn)))
        }
        return body
    }
    override fun stream(input:JSONObject,delta:(String)->Unit) = stream(input,{},delta)

    internal fun stream(input:JSONObject,dispatch:()->Unit,delta:(String)->Unit,progress:((String)->Unit)?=null){
        val coach=input.optBoolean("inkCoach")
        val initialBody=requestBody(input, stripThinkingParams = false)
        val hasThinkingParam = initialBody.has("reasoning_effort") || initialBody.has("reasoning") || initialBody.has("thinking")
        if(stopped)return
        val token=bearer()
        if(stopped)return
        val url=base+if(responses)"/responses" else "/chat/completions"

        fun executeAttempt(body: JSONObject): Pair<Int, String> {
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
                val code = http.responseCode
                if (code !in 200..299) {
                    val errText = runCatching { http.errorStream?.bufferedReader()?.use { it.readText().take(2000) } }.getOrNull().orEmpty()
                    return code to errText
                }
                if(coach){
                    http.inputStream.bufferedReader().use { reader -> delta(CoachWire.readVisible(reader,responses,InkAction.entries.firstOrNull { it.name == input.optString("coachAction") },coachFinish,progress)) }
                    return code to ""
                }
                http.inputStream.bufferedReader().use { reader -> readEvents(reader,delta) }
                return code to ""
            }finally{http.disconnect();connection=null}
        }

        var (code, errText) = executeAttempt(initialBody)
        if (code !in 200..299 && hasThinkingParam && !stopped && allowParameterRetry &&
            ThinkingEffort.isUnsupportedThinkingError(code, errText)) {
            // Auto-retry ONCE cleanly without thinking/reasoning params so third-party OpenAI-compatible proxies never break.
            val fallbackBody = requestBody(input, stripThinkingParams = true)
            val retried = executeAttempt(fallbackBody)
            code = retried.first
            errText = retried.second
        }
        if (code !in 200..299) {
            if (coach) {
                when (code) {
                    408,504 -> throw CoachFailure(InkError.TIMEOUT)
                    429 -> throw CoachFailure(InkError.RATE_LIMIT)
                    in 500..599 -> throw CoachFailure(InkError.PROVIDER_BUSY)
                    else -> throw CoachFailure(InkError.PROVIDER_CONFIG)
                }
            }
            throw ModelFailure("HTTP $code · 请检查模型、凭据、额度和参数")
        }
    }

    internal fun readEvents(reader:java.io.BufferedReader,delta:(String)->Unit) {
        val calls=mutableMapOf<Int,StringBuilder>()
        var total=0
        var done=false
        var visible=false
        fun deliver(text:String) {
            if(text.isNotEmpty()){visible=true;delta(text)}
        }
        fun emitContent(part:JSONObject?){
            if(part==null || part.optString("role","assistant")!="assistant")return
            when(val value=part.opt("content")){
                is String->deliver(value)
                is JSONArray->for(piece in value.items())if(piece.optString("type") in setOf("text","output_text"))
                    (piece.opt("text") as? String)?.let(::deliver)
            }
        }
        fun snapshot(response:JSONObject?){
            if(visible || response==null)return
            val text=response.opt("output_text") as? String
            if(!text.isNullOrEmpty())deliver(text)
            else response.optJSONArray("output")?.items()?.filter{it.optString("type")=="message"}?.forEach(::emitContent)
        }
        while(!stopped){
            val line=reader.readLine()?.trim()?.removePrefix("\uFEFF")?:break
            val whole=line.startsWith("{")
            if(!whole&&!line.startsWith("data:"))continue
            val data=if(whole)line else line.substring(5).trim()
            if(data=="[DONE]"){done=!responses;break}
            if(data.isEmpty())continue
            total+=data.length
            if(total>4_000_000)throw ModelFailure("响应过长，已停止")
            val event=JSONObject(data)
            if(event.has("error"))throw ModelFailure("服务端返回错误")
            if(responses)when(event.optString("type")){
                "response.output_text.delta","response.refusal.delta"->deliver(event.getString("delta"))
                "response.output_text.done"->if(!visible)deliver(event.optString("text"))
                "response.function_call_arguments.delta"->calls.getOrPut(event.optInt("output_index")){StringBuilder()}.append(event.getString("delta"))
                "response.completed"->{snapshot(event.optJSONObject("response"));done=true;break}
                "response.incomplete","response.failed","error"->{
                    snapshot(event.optJSONObject("response"))
                    throw ModelFailure("生成未完成，请重试")
                }
                else->if(whole){
                    snapshot(event)
                    done=event.optString("status")=="completed"
                    break
                }
            } else {
                val choice=event.optJSONArray("choices")?.optJSONObject(0)?:continue
                val part=choice.optJSONObject("delta")
                emitContent(part)
                if(!visible)emitContent(choice.optJSONObject("message"))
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
