package com.allient.folio

import android.util.AtomicFile
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** Called on historyIO. A failed write never replaces the last valid collection. */
internal class StudioArchive(dir: File) {
    private val store = AtomicFile(File(dir, "studio-model-v1.json"))

    fun handle(d: JSONObject): JSONObject {
        val all = try {
            JSONObject(String(store.readFully(), Charsets.UTF_8))
        } catch (_: java.io.FileNotFoundException) {
            JSONObject()
        }
        val reply = jo("type" to "studioSaved", "ticket" to d.getString("ticket"))
        if (d.getString("type") == "studioList")
            return reply.put("type", "studioList").put("records", JSONArray(all.keys().asSequence().map { all.getJSONObject(it) }.toList()))
        val id = d.getString("id")
        require(id.matches(Regex("[a-zA-Z0-9-]{8,64}")))
        if (d.getString("type") == "studioRemove") all.remove(id)
        else {
            require(d.getString("type") == "studioPut")
            val record = d.getJSONObject("record")
            require(record.getInt("version") == 1 && record.getString("id") == id)
            require(record.getString("kind") in setOf("quiz","cards","map"))
            require(record.getJSONArray("refs").length() in 1..12)
            require(record.getJSONArray("refs").items().none { it.has("text") || it.has("quote") })
            require(!record.has("sources") && !record.has("content") && !record.has("system"))
            all.put(id, record)
        }
        val bytes = all.toString().toByteArray()
        require(bytes.size <= 3_000_000)
        val out = store.startWrite()
        try {
            out.write(bytes)
            store.finishWrite(out)
        } catch (e: Exception) {
            store.failWrite(out)
            throw e
        }
        return reply
    }

    /** Returns every learning.db docId referenced by saved Studio works so deduplication never orphans citations. */
    fun referencedDocIds(): Set<String> = runCatching {
        val all = JSONObject(String(store.readFully(), Charsets.UTF_8))
        buildSet {
            val keys = all.keys()
            while (keys.hasNext()) {
                val rec = all.optJSONObject(keys.next()) ?: continue
                val refs = rec.optJSONArray("refs") ?: continue
                for (i in 0 until refs.length()) {
                    val docId = refs.optJSONObject(i)?.optString("docId").orEmpty()
                    if (docId.isNotEmpty()) add(docId)
                }
            }
        }
    }.getOrDefault(emptySet())
}

// Capture only assistant-visible deltas already decoded by RemoteTeacher.
// A broken later frame must not erase earlier text. Cancellation is never a partial success.
internal class StudioText {
    var incomplete = false
        private set

    fun collect(cancelled: () -> Boolean, stream: ((String) -> Unit) -> Unit): String {
        val out = StringBuilder()
        try {
            stream { piece ->
                val remaining = 64000 - out.length
                out.append(piece, 0, minOf(remaining, piece.length))
                if (piece.length > remaining) throw ModelFailure("结果过长")
            }
        } catch (e: Exception) {
            if (cancelled() || out.isBlank() || (e !is java.io.IOException && e !is org.json.JSONException)) throw e
            incomplete = true
        }
        if (cancelled()) throw java.util.concurrent.CancellationException()
        return out.toString()
    }
}

internal class StudioRun(private val cfg: JSONObject) {
    private val remote = RemoteTeacher(cfg, null, allowParameterRetry = false)
    private val text = StudioText()
    val incomplete get() = text.incomplete
    @Volatile private var cancelled = false
    fun stop() {
        cancelled = true
        remote.stop()
    }

    // Compare the actual payload with fresh SQLite rows before opening a connection.
    fun generate(d: JSONObject, fresh: JSONArray): String {
        if (cfg.optString("source") == "ChatGPT" || cfg.optString("key").isBlank() ||
            cfg.optString("model").isBlank() || cfg.optString("model") != d.optString("model"))
            throw ModelFailure("请选择已配置 API 密钥的模型，重新核对后生成")
        val content = d.getString("content")
        val system = d.getString("system")
        require(content.length <= 23000 && system.length <= 3000)
        val refs = d.getJSONArray("refs")
        val sources = JSONObject(content).getJSONArray("sources")
        require(sources.length() in 1..12 && sources.length() == fresh.length() && refs.length() == fresh.length())
        for (i in 0 until fresh.length()) {
            val row = fresh.getJSONObject(i)
            val ref = refs.getJSONObject(i)
            val part = sources.getJSONObject(i)
            if (part.getInt("id") != i + 1 || part.getJSONArray("lines").items().joinToString("") { it.getString("text") } != row.getString("text") ||
                listOf("docId","location","pageId").any { row.optString(it) != ref.optString(it) })
                throw ModelFailure("资料已变化，请重新核对片段")
        }
        val input = jo("system" to system, "textOnly" to true,
            "messages" to JSONArray().put(jo("role" to "user", "content" to content)))
        return text.collect({ cancelled }) { emit -> remote.stream(input, emit) }
    }
}
