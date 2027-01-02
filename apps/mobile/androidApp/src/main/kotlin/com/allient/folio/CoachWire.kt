package com.allient.folio

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.BufferedReader
import java.io.IOException

private val LEGACY_NULLABLE_KEYS = setOf("mark", "span", "guide", "direction")
private val RICH_NULLABLE_KEYS = setOf(
    "mark", "span", "guide", "direction", "box", "stem", "caption", "label",
    "labelPos", "color", "fill", "domain", "startAngle", "endAngle", "strokeWidth",
    "keyPoints", "xLabel", "yLabel",
)
private val STRICT_INT_KEYS = setOf("step", "id", "dependsOnStep", "ticks", "checkVersion", "evidenceId", "boxScale", "column", "columns")

/** A duplicate field must not overwrite an earlier answer, refusal or review. */
internal fun strictCoachObject(raw: String, envelope: Boolean = false, rich: Boolean = false): JsonObject {
    val reader = JsonReader(raw.reader()).apply { strictness = Strictness.STRICT }
    val maxDepth = when {
        envelope -> 16
        rich -> 12
        else -> 4
    }
    val maxObjKeys = when {
        envelope -> 256
        rich -> 64
        else -> 8
    }
    val maxArrSize = when {
        envelope -> 2048
        rich -> 256
        else -> 32
    }
    val nullableKeys = if (rich) RICH_NULLABLE_KEYS else LEGACY_NULLABLE_KEYS

    fun read(depth: Int, parentKey: String? = null): JsonElement {
        require(depth <= maxDepth)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    require(!has(key) && size() < maxObjKeys)
                    if (!envelope && reader.peek() == JsonToken.NULL && (rich || key in nullableKeys)) {
                        reader.nextNull()
                        add(key, JsonNull.INSTANCE)
                    } else add(key, read(depth + 1, key))
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                reader.beginArray()
                while (reader.hasNext()) {
                    require(size() < maxArrSize)
                    add(read(depth + 1, parentKey))
                }
                reader.endArray()
            }
            JsonToken.STRING -> JsonPrimitive(reader.nextString())
            JsonToken.NUMBER -> {
                val token = reader.nextString()
                when {
                    envelope -> JsonPrimitive(token.toBigDecimal())
                    rich && parentKey !in STRICT_INT_KEYS -> JsonPrimitive(token.toBigDecimal())
                    rich && token.matches(Regex("""-?\d+\.0+""")) -> JsonPrimitive(token.substringBefore('.').toInt())
                    else -> JsonPrimitive(token.toInt())
                }
            }
            JsonToken.NULL -> { require(envelope || rich); reader.nextNull(); JsonNull.INSTANCE }
            JsonToken.BOOLEAN -> { require(envelope || rich); JsonPrimitive(reader.nextBoolean()) }
            else -> error("Unexpected JSON token")
        }
    }
    val result = read(0).asJsonObject
    require(reader.peek() == JsonToken.END_DOCUMENT)
    return result
}

/** Only final assistant text reaches the coach. Never interpret reasoning, tools or refusals as a grade. */
internal object CoachWire {
    private fun fail(error: InkError = InkError.BAD_ENVELOPE): Nothing = throw CoachFailure(error)
    private fun JsonObject.value(key: String) = get(key)?.takeUnless { it.isJsonNull }
    private fun JsonElement.string() = asJsonPrimitive.let { if (it.isString) it.asString else fail() }
    private fun JsonObject.text(key: String) = value(key)?.string()

    private fun part(block: JsonObject): String = when (block.text("type")) {
        "text","output_text" -> block.text("text") ?: fail()
        "refusal" -> fail(InkError.REFUSED)
        else -> fail()
    }

    private fun message(msg: JsonObject): String {
        if (msg.text("role")?.let { it != "assistant" } == true) fail()
        if (!msg.text("refusal").isNullOrBlank()) fail(InkError.REFUSED)
        if (msg.value("function_call") != null ||
            msg.value("tool_calls")?.let { !it.isJsonArray || it.asJsonArray.size() > 0 } == true) fail()
        val content = msg.value("content") ?: return ""
        return if (content.isJsonArray) content.asJsonArray.joinToString("") { part(it.asJsonObject) }
            else content.string()
    }

    private fun finalOutput(response: JsonObject): String {
        if (response.value("error") != null || response.text("status")?.let { it != "completed" } == true)
            fail(InkError.INCOMPLETE)
        val output = response.value("output")?.asJsonArray ?: return response.text("output_text").orEmpty()
        val messages = output.map { it.asJsonObject }.filter { it.text("type") != "reasoning" }
        if (messages.isEmpty()) return ""
        val item = messages.single()
        if (item.text("type") != "message" || item.text("status")?.let { it != "completed" } == true) fail()
        return message(item).also { if (response.text("output_text")?.let { t -> t != it } == true) fail() }
    }

    fun read(reader: BufferedReader, responses: Boolean, onFinish: ((String, Int) -> Unit)? = null): String =
        readAction(reader,responses,null,onFinish)

    fun readAction(reader: BufferedReader, responses: Boolean, action: InkAction?, onFinish: ((String, Int) -> Unit)? = null): String = try {
        decode(reader,responses,action,onFinish)
    } catch (e: CoachFailure) { throw e }
    catch (e: com.google.gson.stream.MalformedJsonException) { fail() }
    catch (e: java.io.EOFException) { fail(InkError.INCOMPLETE) }
    catch (e: IOException) { throw e }
    catch (_: Exception) { fail() }

    /** Keep assistant content already decoded, never the SSE envelope, tool call or reasoning fields. */
    fun readVisible(reader:BufferedReader,responses:Boolean,action:InkAction?,onFinish:((String,Int)->Unit)?=null,
                    progress:((String)->Unit)?=null):String {
        val visible=StringBuilder()
        return try { decode(reader,responses,action,onFinish,visible,progress) }
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){
            if(visible.isNotBlank())StudyDrafts.interrupted(visible.toString())
            else throw e as? CoachFailure ?: CoachFailure(if(e is java.net.SocketTimeoutException)InkError.TIMEOUT else InkError.NO_REPLY)
        }
    }

    private fun decode(reader: BufferedReader, responses: Boolean, action: InkAction?, onFinish: ((String, Int) -> Unit)?,
                       result:StringBuilder=StringBuilder(),progress:((String)->Unit)?=null): String {
        var total = 0
        fun interrupted(): String = action?.let { CoachFragments.recover(result.toString(),it) }
            ?: fail(InkError.INCOMPLETE)
        fun append(text: String, snapshot: Boolean = false) {
            if (snapshot && result.isNotEmpty()) {
                if (text != result.toString()) fail()
                return
            }
            val kept=text.take(32000-result.length)
            result.append(kept)
            if(kept.isNotEmpty())progress?.invoke(kept)
            if(kept.length!=text.length)fail(InkError.INCOMPLETE)
        }
        fun line(): String? {
            val raw = reader.readLine() ?: return null
            total += raw.length + 1
            if (total > 4_000_000) fail(InkError.INCOMPLETE)
            return raw.trim().removePrefix("\uFEFF").trim()
        }
        var started = false
        var textDone = false
        var messageIndex: String? = null
        fun sameOutput(event: JsonObject) {
            val index=event.value("output_index")?.toString() ?: return
            if (messageIndex != null && messageIndex != index) fail()
            messageIndex=index
        }
        while (true) {
            val row = try { line() } catch (e: IOException) {
                if (result.isEmpty() || action == null) throw e
                return interrupted()
            } ?: if (started) return interrupted() else fail(InkError.NO_REPLY)
            if (row.isBlank() || row.startsWith(':') || row.startsWith("event:") ||
                row.startsWith("id:") || row.startsWith("retry:")) continue
            val sse = row.startsWith("data:")
            val data = if (sse) row.substring(5).trim() else {
                if (started || !row.startsWith('{')) fail()
                buildString {
                    this.append(row)
                    while (true) {
                        val next = line() ?: break
                        this.append('\n').append(next)
                    }
                }
            }
            if (data.isEmpty()) continue
            if (data == "[DONE]") {
                if (responses) fail(InkError.INCOMPLETE)
                onFinish?.invoke("done", result.length)
                break
            }
            started = true
            val event = try { strictCoachObject(data,envelope = true) }
            catch (e: java.io.EOFException) {
                if (!sse || result.isEmpty() || action == null) throw e
                return interrupted()
            }
            if (event.value("error") != null) fail(InkError.REFUSED)
            if (responses) {
                if (!sse) { append(finalOutput(event)); break }
                when (event.text("type")) {
                    "response.output_text.delta" -> {
                        if (textDone) fail()
                        sameOutput(event)
                        append(event.text("delta") ?: fail())
                    }
                    "response.output_text.done" -> {
                        sameOutput(event)
                        append(event.text("text") ?: fail(),snapshot=true)
                        textDone=true
                    }
                    "response.output_item.added","response.output_item.done" -> {
                        val item=event.value("item")?.asJsonObject ?: fail()
                        when (item.text("type")) {
                            "reasoning" -> Unit
                            "message" -> {
                                sameOutput(event)
                                val text=message(item)
                                if (event.text("type") == "response.output_item.done") {
                                    if (item.text("status")?.let { it != "completed" } == true) fail(InkError.INCOMPLETE)
                                    append(text,snapshot=true)
                                    textDone=true
                                } else if (text.isNotEmpty()) fail()
                            }
                            else -> fail()
                        }
                    }
                    "response.content_part.added","response.content_part.done" -> {
                        val block=event.value("part")?.asJsonObject ?: fail()
                        sameOutput(event)
                        val text=part(block)
                        if (event.text("type") == "response.content_part.done") {
                            append(text,snapshot=true)
                            textDone=true
                        }
                    }
                    "response.refusal.delta","response.refusal.done" -> fail(InkError.REFUSED)
                    "response.completed" -> {
                        val final = event.value("response")?.asJsonObject
                        if (final != null) {
                            val snapshot = finalOutput(final)
                            if (final.has("output") || final.has("output_text")) append(snapshot,snapshot = true)
                        }
                        break
                    }
                    "response.incomplete" -> if (event.getAsJsonObject("response")?.getAsJsonObject("incomplete_details")?.text("reason") == "max_output_tokens") return interrupted() else fail(InkError.INCOMPLETE)
                    "response.failed","error" -> fail(InkError.INCOMPLETE)
                    "response.function_call_arguments.delta","response.function_call_arguments.done" -> fail()
                }
            } else {
                val choices = event.getAsJsonArray("choices")
                if (choices.size() == 0 && sse) continue
                val choice = choices.single().asJsonObject
                if (choice.value("index")?.toString()?.let { it != "0" } == true) fail()
                val chunk = choice.value("delta")
                val full = choice.value("message")
                if (chunk != null && full != null || !sse && full == null && progress==null) fail()
                if (chunk != null) append(message(chunk.asJsonObject))
                if (full != null) append(message(full.asJsonObject),snapshot = true)
                val finish = choice.text("finish_reason")
                if (!finish.isNullOrEmpty()) onFinish?.invoke(when (finish) {
                    "stop", "length", "content_filter", "insufficient_system_resource" -> finish
                    else -> "other"
                },result.length)
                when (finish) {
                    "stop" -> break
                    "length","insufficient_system_resource" -> return interrupted()
                    "content_filter" -> fail(InkError.REFUSED)
                    null,"" -> if (!sse) return interrupted()
                    else -> fail()
                }
            }
        }
        return result.toString().ifBlank { fail(InkError.NO_REPLY) }
    }
}
