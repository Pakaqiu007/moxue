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
}

internal class StudioRun(private val cfg: JSONObject) {
    private val remote = RemoteTeacher(cfg, null, allowParameterRetry = false)
    fun stop() = remote.stop()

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
        val out = StringBuilder()
        remote.stream(input) {
            if (out.length + it.length > 64000) throw ModelFailure("结果过长，请减少数量后重试")
            out.append(it)
        }
        return out.toString()
    }
}
