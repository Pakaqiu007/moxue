package com.allient.folio

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.util.UUID

internal data class CustomOutlineItem(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val pageId: String,
    val pageIndex: Int,
)

internal data class NotebookOutlineMeta(
    val pdfOutlines: List<DocOutlineNode> = emptyList(),
    val customOutlines: List<CustomOutlineItem> = emptyList(),
    val bookmarks: List<String> = emptyList(),
)

/**
 * Lightweight, atomic per-notebook metadata store for:
 * - Extracted PDF multi-level outlines
 * - User-created custom outline entries
 * - Bookmarked page IDs
 *
 * Uses pure-Kotlin [JsonWriter]/[JsonPull] so it works identically on Android and in JVM unit tests
 * without touching `knotes.db` or altering notebook backup JSON signatures.
 */
internal class NotebookOutlineRepository(private val dir: File) {
    private val cache = HashMap<String, NotebookOutlineMeta>()

    @Synchronized
    fun read(noteId: String): NotebookOutlineMeta {
        cache[noteId]?.let { return it }
        val file = metaFile(noteId)
        val loaded = if (file.isFile) runCatching { parseMeta(file.readText(Charsets.UTF_8)) }.getOrDefault(NotebookOutlineMeta())
        else NotebookOutlineMeta()
        cache[noteId] = loaded
        return loaded
    }

    @Synchronized
    fun write(noteId: String, meta: NotebookOutlineMeta) {
        cache[noteId] = meta
        dir.mkdirs()
        val dest = metaFile(noteId)
        val tmp = File(dir, "${dest.name}.tmp")
        tmp.writeText(serializeMeta(meta), Charsets.UTF_8)
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
    }

    @Synchronized
    fun savePdfOutlines(noteId: String, outlines: List<DocOutlineNode>, append: Boolean = false) {
        if (outlines.isEmpty()) return
        val current = read(noteId)
        val next = if (append && current.pdfOutlines.isNotEmpty()) {
            current.copy(pdfOutlines = current.pdfOutlines + outlines)
        } else {
            current.copy(pdfOutlines = outlines)
        }
        write(noteId, next)
    }

    @Synchronized
    fun toggleBookmark(noteId: String, pageId: String): NotebookOutlineMeta {
        val current = read(noteId)
        val nextBookmarks = if (pageId in current.bookmarks) current.bookmarks.filterNot { it == pageId }
        else current.bookmarks + pageId
        return current.copy(bookmarks = nextBookmarks).also { write(noteId, it) }
    }

    @Synchronized
    fun addCustomOutline(noteId: String, title: String, pageId: String, pageIndex: Int): NotebookOutlineMeta {
        val trimmed = title.trim()
        val current = read(noteId)
        if (trimmed.isEmpty()) return current
        val item = CustomOutlineItem(title = trimmed, pageId = pageId, pageIndex = pageIndex)
        return current.copy(customOutlines = current.customOutlines + item).also { write(noteId, it) }
    }

    @Synchronized
    fun removeCustomOutline(noteId: String, id: String): NotebookOutlineMeta {
        val current = read(noteId)
        val next = current.copy(customOutlines = current.customOutlines.filterNot { it.id == id })
        return next.also { write(noteId, it) }
    }

    private fun metaFile(noteId: String): File {
        val safe = noteId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(dir, "$safe.json")
    }

    companion object {
        fun serializeMeta(meta: NotebookOutlineMeta): String {
            val root = JsonObject()
            val bookmarks = JsonArray()
            meta.bookmarks.forEach { bookmarks.add(it) }
            root.add("bookmarks", bookmarks)
            val custom = JsonArray()
            for (item in meta.customOutlines) {
                custom.add(JsonObject().apply {
                    addProperty("id", item.id)
                    addProperty("title", item.title)
                    addProperty("pageId", item.pageId)
                    addProperty("pageIndex", item.pageIndex)
                })
            }
            root.add("customOutlines", custom)
            root.add("pdfOutlines", writeNodes(meta.pdfOutlines))
            return root.toString()
        }

        private fun writeNodes(nodes: List<DocOutlineNode>): JsonArray {
            val arr = JsonArray()
            for (node in nodes) {
                arr.add(JsonObject().apply {
                    addProperty("id", node.id)
                    addProperty("title", node.title)
                    node.pageIndex?.let { addProperty("pageIndex", it) }
                    node.pageId?.let { addProperty("pageId", it) }
                    if (node.children.isNotEmpty()) add("children", writeNodes(node.children))
                })
            }
            return arr
        }

        fun parseMeta(text: String): NotebookOutlineMeta {
            val root = JsonParser.parseString(text).asJsonObject
            val bookmarks = root.getAsJsonArray("bookmarks")?.mapNotNull { el ->
                if (el.isJsonPrimitive) el.asString.takeIf { it.isNotBlank() } else null
            }.orEmpty().distinct()
            val custom = root.getAsJsonArray("customOutlines")?.mapNotNull { el ->
                if (!el.isJsonObject) return@mapNotNull null
                val obj = el.asJsonObject
                val title = obj.get("title")?.asString?.trim().orEmpty()
                val pageId = obj.get("pageId")?.asString.orEmpty()
                if (title.isEmpty() || pageId.isEmpty()) null
                else CustomOutlineItem(
                    id = obj.get("id")?.asString?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
                    title = title,
                    pageId = pageId,
                    pageIndex = runCatching { obj.get("pageIndex")?.asInt ?: 0 }.getOrDefault(0).coerceAtLeast(0),
                )
            }.orEmpty()
            val pdf = root.getAsJsonArray("pdfOutlines")?.let(::parseNodes).orEmpty()
            return NotebookOutlineMeta(pdfOutlines = pdf, customOutlines = custom, bookmarks = bookmarks)
        }

        private fun parseNodes(arr: JsonArray): List<DocOutlineNode> =
            arr.mapNotNull { el ->
                if (!el.isJsonObject) return@mapNotNull null
                val obj = el.asJsonObject
                val title = obj.get("title")?.asString?.trim().orEmpty()
                if (title.isEmpty()) return@mapNotNull null
                val pageIndex = obj.get("pageIndex")?.takeIf { !it.isJsonNull }?.let { runCatching { it.asInt }.getOrNull() }?.takeIf { it >= 0 }
                val pageId = obj.get("pageId")?.takeIf { !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
                val children = obj.getAsJsonArray("children")?.let(::parseNodes).orEmpty()
                DocOutlineNode(
                    id = obj.get("id")?.asString?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString(),
                    title = title,
                    pageIndex = pageIndex,
                    pageId = pageId,
                    children = children,
                )
            }
    }
}

/** App-wide observable facade backed by `filesDir/notebook-meta/`. */
internal object NotebookOutlineStore {
    @Volatile private var repo: NotebookOutlineRepository? = null
    @Volatile private var repoDir: String? = null

    /** Bumped on every mutation so Compose sidebars recompose immediately across panes. */
    var revision by mutableIntStateOf(0)
        private set

    private fun repository(context: Context): NotebookOutlineRepository {
        val dir = File(context.applicationContext.filesDir, "notebook-meta")
        val path = dir.absolutePath
        val existing = repo
        if (existing != null && repoDir == path) return existing
        return synchronized(this) {
            val again = repo
            if (again != null && repoDir == path) again
            else NotebookOutlineRepository(dir).also { repo = it; repoDir = path }
        }
    }

    fun read(context: Context, noteId: String): NotebookOutlineMeta = repository(context).read(noteId)

    fun savePdfOutlines(context: Context, noteId: String, outlines: List<DocOutlineNode>, append: Boolean = false) {
        if (outlines.isEmpty()) return
        repository(context).savePdfOutlines(noteId, outlines, append)
        revision++
    }

    fun toggleBookmark(context: Context, noteId: String, pageId: String): NotebookOutlineMeta =
        repository(context).toggleBookmark(noteId, pageId).also { revision++ }

    fun addCustomOutline(context: Context, noteId: String, title: String, pageId: String, pageIndex: Int): NotebookOutlineMeta =
        repository(context).addCustomOutline(noteId, title, pageId, pageIndex).also { revision++ }

    fun removeCustomOutline(context: Context, noteId: String, id: String): NotebookOutlineMeta =
        repository(context).removeCustomOutline(noteId, id).also { revision++ }
}
