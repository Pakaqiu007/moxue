package com.allient.folio

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Xml
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile
import kotlin.math.ln

private val words = Regex("[a-z0-9]+|[\\u3400-\\u9fff]+")
private fun terms(text: String) = words.findAll(text.lowercase()).flatMap {
    val s = it.value
    if (s.first().code < 128 || s.length == 1) sequenceOf(s)
    else s.asSequence().map { c -> c.toString() } + s.windowedSequence(2)
}.distinct()

private data class PageSlice(val label: String, val text: String, val pageId: String = "", val pageIndex: Int = -1, val outline: String = "")
private data class PassageChunk(val label: String, val text: String, val pageId: String, val pageIndex: Int, val outline: String)
internal data class FileImportResult(val docId: String, val refId: String, val deduplicated: Boolean)
internal class CourseImportError(val hint: String) : Exception()
private fun checkCourse(valid: Boolean, hint: String) {
    if (!valid) throw CourseImportError(hint)
}

/** Local only. Only selected candidates cross to the classroom for review. */
internal class LearningStore(private val ctx: Context, name: String = "learning.db") :
    SQLiteOpenHelper(ctx, name, null, 3), CoachMemory {
    private val trackBackup = name == "learning.db"

    private fun changed() {
        if (trackBackup) LocalBackupStore(ctx).markChanged()
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE docs(id TEXT PRIMARY KEY,name TEXT,pages INTEGER,kind TEXT DEFAULT 'file',ref_id TEXT DEFAULT '',updated_at INTEGER DEFAULT 0)")
        db.execSQL("CREATE VIRTUAL TABLE passages USING fts4(doc,location,body,terms,notindexed=doc,notindexed=location,notindexed=body)")
        db.execSQL("CREATE TABLE passage_meta(doc TEXT,location TEXT,page_id TEXT,page_index INTEGER,outline TEXT DEFAULT '',PRIMARY KEY(doc,location))")
        db.execSQL("CREATE TABLE spaces(id TEXT PRIMARY KEY,name TEXT,doc_ids TEXT)")
        db.execSQL("CREATE TABLE cards(id TEXT PRIMARY KEY,title TEXT,tags TEXT,payload TEXT,schedule TEXT)")
        ensureFingerprints(db)
        DeckStore(db).create()
    }

    private fun ensureFingerprints(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS doc_fingerprints(doc_id TEXT PRIMARY KEY,content_hash TEXT NOT NULL DEFAULT '',text_hash TEXT NOT NULL DEFAULT '')")
        db.execSQL("CREATE INDEX IF NOT EXISTS doc_fingerprints_content ON doc_fingerprints(content_hash)")
        db.execSQL("CREATE INDEX IF NOT EXISTS doc_fingerprints_text ON doc_fingerprints(text_hash)")
    }

    private fun nextTopTimestamp(db: SQLiteDatabase): Long {
        val maxUpdated = db.rawQuery("SELECT COALESCE(MAX(updated_at), 0) FROM docs", null).use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }
        return maxOf(System.currentTimeMillis(), maxUpdated + 1L)
    }

    private fun chunkSlices(pages: List<PageSlice>): List<PassageChunk> = buildList {
        for (slice in pages) {
            val s = slice.text
            var start = 0
            var chunkIndex = 0
            while (true) {
                var end = minOf(start + 960, s.length)
                if (end < s.length) {
                    val boundary = s.lastIndexOfAny(charArrayOf('。', '！', '？', '?', '!', ';', '；', '\n'), end - 1)
                    if (boundary > start + 520) end = boundary + 1
                }
                val part = s.substring(start, end).trim()
                if (part.isNotEmpty()) {
                    chunkIndex++
                    val label = if (start == 0 && end == s.length) slice.label else "${slice.label} · 段 $chunkIndex"
                    add(PassageChunk(label, part, slice.pageId, slice.pageIndex, slice.outline))
                }
                if (end >= s.length) break
                start = (end - 120).coerceAtLeast(start + 1)
            }
        }
    }

    private fun backfillMissingTextHashes(db: SQLiteDatabase) {
        ensureFingerprints(db)
        val missing = mutableListOf<String>()
        db.rawQuery(
            "SELECT d.id FROM docs d LEFT JOIN doc_fingerprints f ON f.doc_id=d.id WHERE COALESCE(d.kind,'file')='file' AND COALESCE(f.text_hash,'')=''",
            null
        ).use { c ->
            while (c.moveToNext()) missing += c.getString(0)
        }
        if (missing.isEmpty()) return
        for (docId in missing) {
            val pairs = mutableListOf<Pair<String, String>>()
            db.rawQuery("SELECT location,body FROM passages WHERE doc=? ORDER BY rowid", arrayOf(docId)).use { c ->
                while (c.moveToNext()) pairs += c.getString(0).orEmpty() to c.getString(1).orEmpty()
            }
            val textHash = LearningDeduplicator.textFingerprint(pairs)
            if (textHash.isNotEmpty()) {
                val existingHash = db.rawQuery("SELECT content_hash FROM doc_fingerprints WHERE doc_id=?", arrayOf(docId)).use {
                    if (it.moveToFirst()) it.getString(0).orEmpty() else ""
                }
                db.execSQL(
                    "INSERT OR REPLACE INTO doc_fingerprints(doc_id,content_hash,text_hash) VALUES(?,?,?)",
                    arrayOf(docId, existingHash, textHash)
                )
            }
        }
    }

    fun findExistingFileByHash(contentHash: String): Pair<String, String>? {
        if (contentHash.isBlank()) return null
        val db = writableDatabase
        ensureFingerprints(db)
        return findFileByContentHash(db, contentHash)
    }

    private fun findFileByContentHash(db: SQLiteDatabase, contentHash: String): Pair<String, String>? {
        if (contentHash.isBlank()) return null
        return db.rawQuery(
            """SELECT d.id,COALESCE(d.ref_id,'') FROM docs d
               JOIN doc_fingerprints f ON f.doc_id=d.id
               WHERE COALESCE(d.kind,'file')='file' AND f.content_hash=?
               ORDER BY CASE WHEN COALESCE(d.ref_id,'')<>'' THEN 0 ELSE 1 END, d.updated_at DESC, d.rowid DESC LIMIT 1""",
            arrayOf(contentHash)
        ).use { if (it.moveToFirst()) it.getString(0) to it.getString(1) else null }
    }

    private fun findFileByTextHashAndTitle(db: SQLiteDatabase, textHash: String, name: String): Pair<String, String>? {
        if (textHash.isBlank()) return null
        val key = DocumentTitles.matchKey(name)
        if (key.isEmpty()) return null
        return db.rawQuery(
            """SELECT d.id,d.name,COALESCE(d.ref_id,'') FROM docs d
               JOIN doc_fingerprints f ON f.doc_id=d.id
               WHERE COALESCE(d.kind,'file')='file' AND f.text_hash=?
               ORDER BY CASE WHEN COALESCE(d.ref_id,'')<>'' THEN 0 ELSE 1 END, d.updated_at DESC, d.rowid DESC""",
            arrayOf(textHash)
        ).use { c ->
            while (c.moveToNext()) {
                if (DocumentTitles.matchKey(c.getString(1).orEmpty()) == key) {
                    return@use c.getString(0) to c.getString(2)
                }
            }
            null
        }
    }

    fun bindNotebook(docId: String, notebookId: String) {
        if (docId.isBlank() || notebookId.isBlank()) return
        writableDatabase.execSQL("UPDATE docs SET ref_id=? WHERE id=?", arrayOf(notebookId, docId))
    }

    fun cleanupLegacyDuplicates(
        protectedDocIds: Set<String> = emptySet(),
        liveNotebookIds: Set<String> = emptySet(),
    ): Map<String, String> {
        val db = writableDatabase
        ensureFingerprints(db)
        backfillMissingTextHashes(db)
        val records = mutableListOf<DocRecord>()
        db.rawQuery(
            """SELECT d.id,d.name,d.pages,COALESCE(d.kind,'file'),COALESCE(d.ref_id,''),COALESCE(d.updated_at,0),d.rowid,
                      COALESCE(f.content_hash,''),COALESCE(f.text_hash,'')
               FROM docs d LEFT JOIN doc_fingerprints f ON f.doc_id=d.id
               WHERE COALESCE(d.kind,'file')='file'""",
            null
        ).use { c ->
            while (c.moveToNext()) {
                records += DocRecord(
                    id = c.getString(0),
                    name = c.getString(1).orEmpty(),
                    pages = c.getInt(2),
                    kind = c.getString(3),
                    refId = c.getString(4),
                    updatedAt = c.getLong(5),
                    rowOrder = c.getLong(6),
                    contentHash = c.getString(7),
                    textHash = c.getString(8),
                )
            }
        }
        val spaceRows = mutableListOf<Pair<String, List<String>>>()
        val spaceReferenced = mutableSetOf<String>()
        db.rawQuery("SELECT id,doc_ids FROM spaces", null).use { c ->
            while (c.moveToNext()) {
                val sid = c.getString(0)
                val ids = runCatching {
                    val arr = JSONArray(c.getString(1))
                    List(arr.length()) { arr.getString(it) }
                }.getOrDefault(emptyList())
                spaceRows += sid to ids
                spaceReferenced += ids
            }
        }
        val plan = LearningDeduplicator.planLegacyMerge(records, spaceReferenced, protectedDocIds, liveNotebookIds)
        if (plan.deleteIds.isEmpty()) return emptyMap()
        db.beginTransaction()
        try {
            for ((keeperId, refId) in plan.transferRefId) {
                db.execSQL("UPDATE docs SET ref_id=? WHERE id=? AND COALESCE(ref_id,'')=''", arrayOf(refId, keeperId))
            }
            for ((keeperId, contentHash) in plan.transferContentHash) {
                db.execSQL("UPDATE doc_fingerprints SET content_hash=? WHERE doc_id=? AND content_hash=''", arrayOf(contentHash, keeperId))
            }
            for ((sid, ids) in spaceRows) {
                val updated = ids.map { plan.remapToKeeper[it] ?: it }.distinct()
                if (updated != ids) {
                    db.execSQL("UPDATE spaces SET doc_ids=? WHERE id=?", arrayOf(JSONArray(updated).toString(), sid))
                }
            }
            for (dupId in plan.deleteIds) {
                db.delete("passages", "doc=?", arrayOf(dupId))
                db.delete("passage_meta", "doc=?", arrayOf(dupId))
                db.delete("doc_fingerprints", "doc_id=?", arrayOf(dupId))
                db.delete("docs", "id=?", arrayOf(dupId))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return plan.remapToKeeper
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) {
            db.execSQL("ALTER TABLE docs ADD COLUMN kind TEXT DEFAULT 'file'")
            db.execSQL("ALTER TABLE docs ADD COLUMN ref_id TEXT DEFAULT ''")
            db.execSQL("ALTER TABLE docs ADD COLUMN updated_at INTEGER DEFAULT 0")
            db.execSQL("CREATE TABLE IF NOT EXISTS passage_meta(doc TEXT,location TEXT,page_id TEXT,page_index INTEGER,outline TEXT DEFAULT '',PRIMARY KEY(doc,location))")
            db.execSQL("CREATE TABLE IF NOT EXISTS spaces(id TEXT PRIMARY KEY,name TEXT,doc_ids TEXT)")
        }
        if (old < 3) DeckStore(db).create()
    }

    fun stageUri(uri: Uri, progress: (String) -> Unit = {}): Pair<String, File> {
        val cr = ctx.contentResolver
        val display = runCatching { cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "资料"
        val suffix = when (cr.getType(uri)) {
            "application/pdf" -> "pdf"
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
            "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
            "text/plain" -> "txt"
            "image/png" -> "png"
            "image/jpeg" -> "jpg"
            "image/webp" -> "webp"
            else -> ""
        }
        val name = if (suffix.isNotBlank() && '.' !in display) "$display.$suffix" else display
        progress("正在读取 " + name.take(64))
        val tmp = File.createTempFile("lesson", ".tmp", ctx.cacheDir)
        try {
            cr.openInputStream(uri)!!.use { input ->
                tmp.outputStream().use { out ->
                    val buffer = ByteArray(65536)
                    var size = 0
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        size += n
                        checkCourse(size <= 64 * 1024 * 1024,"单个文件超过 64 MiB，请拆分后导入")
                        out.write(buffer, 0, n)
                    }
                }
            }
            return name.takeLast(120) to tmp
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    fun importUri(uri: Uri, progress: (String) -> Unit = {}): String {
        val (name, tmp) = stageUri(uri, progress)
        try {
            progress("正在提取文字")
            return importFile(name, tmp, progress)
        } finally { tmp.delete() }
    }

    fun importFile(name: String, file: File, progress: (String) -> Unit = {}): String =
        importFileWithMeta(name, file, progress = progress).docId

    fun importFileWithMeta(
        name: String,
        file: File,
        refId: String = "",
        contentHash: String = "",
        progress: (String) -> Unit = {},
    ): FileImportResult {
        val db = writableDatabase
        ensureFingerprints(db)
        val fileHash = contentHash.ifBlank { LearningDeduplicator.sha256Hex(file) }
        findFileByContentHash(db, fileHash)?.let { (existingId, existingRef) ->
            val top = nextTopTimestamp(db)
            val finalRef = existingRef.ifBlank { refId }
            db.execSQL("UPDATE docs SET updated_at=?, ref_id=? WHERE id=?", arrayOf<Any>(top, finalRef, existingId))
            return FileImportResult(existingId, finalRef, deduplicated = true)
        }
        val pages = mutableListOf<PageSlice>()
        var count = 0
        fun add(label: String, raw: String, pageIndex: Int = -1) {
            val s = raw.replace(Regex("[^\\S\\n]+"), " ").trim()
            count += s.length
            checkCourse(count <= 1_500_000,"提取的文字超过 150 万字符，请分章节导入")
            if (s.isNotEmpty()) pages.add(PageSlice(label, s, "", pageIndex))
        }
        when (name.substringAfterLast('.').lowercase()) {
            "png","jpg","jpeg","webp" -> {
                progress("正在本机识别图片")
                val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(file.path, options)
                checkCourse(options.outWidth > 0 && options.outHeight > 0, "图片无法读取")
                while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 3072)
                    options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
                options.inJustDecodeBounds = false
                val picture = android.graphics.BitmapFactory.decodeFile(file.path, options)
                    ?: throw CourseImportError("图片无法读取")
                CourseOcr(ctx).use { add("图片", it.text(picture), 0) }
            }
            "doc","ppt" -> {
                checkCourse(file.length() <= 32L shl 20, "旧版文档超过 32 MiB，请转换后导入")
                if (name.endsWith(".doc", true)) add("正文", legacyWordParagraphs(file.readBytes()).joinToString("\n"), 0)
                else legacyPowerPointSlides(file.readBytes()).forEachIndexed { index, lines ->
                    add("第 ${index+1} 页", lines.joinToString("\n"), index)
                }
            }
            "pdf" -> {
                PDFBoxResourceLoader.init(ctx.applicationContext)
                PDDocument.load(file, MemoryUsageSetting.setupMixed(8L shl 20)).use { doc ->
                    checkCourse(doc.numberOfPages <= 1000,"PDF 超过 1000 页，请拆分后导入")
                    checkCourse(doc.currentAccessPermission.canExtractContent(),"此 PDF 不允许提取内容")
                    object : PDFTextStripper() {
                        val buf = java.io.StringWriter()
                        override fun endPage(page: com.tom_roush.pdfbox.pdmodel.PDPage) {
                            super.endPage(page)
                            if (currentPageNo % 10 == 0) progress("提取 PDF 第 $currentPageNo 页")
                            add("第 $currentPageNo 页", buf.toString(), currentPageNo - 1)
                            buf.buffer.setLength(0)
                        }
                        fun extract() = writeText(doc, buf)
                    }.extract()
                    doc.numberOfPages
                }.let { countPages ->
                    val present = pages.mapTo(hashSetOf()) { it.pageIndex }
                    if (present.size < countPages) {
                        CourseOcr(ctx).use { ocr ->
                            ocr.readPdf(file,present,progress) { index, text -> add("第 " + (index+1) + " 页",text,index) }
                        }
                        pages.sortBy { it.pageIndex }
                    }
                }
            }
            "pptx","docx" -> ZipFile(file).use { zip ->
                var budget = 32L shl 20
                fun xml(path: String, event: (XmlPullParser) -> Unit) {
                    val entry = requireNotNull(zip.getEntry(path))
                    checkCourse(entry.size in 0..budget,"文档解压后超过 32 MiB，请拆分后导入")
                    budget -= entry.size
                    zip.getInputStream(entry).use { input ->
                        val p = Xml.newPullParser()
                        p.setInput(input,null)
                        while (p.next() != XmlPullParser.END_DOCUMENT)
                            if (p.eventType == XmlPullParser.START_TAG) event(p)
                    }
                }
                fun read(path: String) = buildString {
                    xml(path) { p ->
                        when (p.name) {
                            "t" -> append(p.nextText())
                            "p","br" -> append('\n')
                            "tab" -> append(' ')
                        }
                    }
                }
                if (name.endsWith(".docx",true)) add("正文",read("word/document.xml"),0)
                else {
                    val targets = mutableMapOf<String,String>()
                    xml("ppt/_rels/presentation.xml.rels") { p ->
                        if (p.name == "Relationship") {
                            val target = p.getAttributeValue(null,"Target").orEmpty().removePrefix("/ppt/")
                            if (target.matches(Regex("slides/slide\\d+\\.xml")))
                                targets[p.getAttributeValue(null,"Id")] = "ppt/$target"
                        }
                    }
                    val order = mutableListOf<String>()
                    xml("ppt/presentation.xml") { p ->
                        if (p.name == "sldId") {
                            val i = (0 until p.attributeCount).first { p.getAttributeName(it) == "id" && p.getAttributeNamespace(it).isNotEmpty() }
                            order += requireNotNull(targets[p.getAttributeValue(i)])
                        }
                    }
                    checkCourse(order.size <= 1000,"幻灯片超过 1000 页，请拆分后导入")
                    order.forEachIndexed { i,path -> add("第 "+(i+1)+" 页",read(path),i) }
                }
            }
            "txt","md","json","csv" -> {
                checkCourse(file.length() <= 6_000_000,"文本文件超过 600 万字节，请拆分后导入")
                val text = file.readBytes().decodeToString(throwOnInvalidSequence = true)
                checkCourse('\u0000' !in text,"请将文本另存为 UTF-8 后再导入")
                add("正文",text,0)
            }
            else -> throw CourseImportError("不支持该格式，请选择 PDF、PPTX、DOCX、TXT、MD、CSV 或 JSON")
        }
        checkCourse(pages.isNotEmpty(),"没有提取到可检索文字，请检查文件内容，或选择有文字层的版本")
        progress("正在建立索引")
        val chunks = chunkSlices(pages)
        val textHash = LearningDeduplicator.textFingerprint(chunks.map { it.label to it.text })
        backfillMissingTextHashes(db)
        findFileByTextHashAndTitle(db, textHash, name)?.let { (existingId, existingRef) ->
            val top = nextTopTimestamp(db)
            val finalRef = existingRef.ifBlank { refId }
            db.beginTransaction()
            try {
                db.execSQL("UPDATE docs SET updated_at=?, ref_id=? WHERE id=?", arrayOf<Any>(top, finalRef, existingId))
                db.execSQL(
                    "INSERT OR REPLACE INTO doc_fingerprints(doc_id,content_hash,text_hash) VALUES(?,?,?)",
                    arrayOf(existingId, fileHash, textHash)
                )
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            return FileImportResult(existingId, finalRef, deduplicated = true)
        }
        val id = UUID.randomUUID().toString()
        writeDocument(id, name, "file", refId, nextTopTimestamp(db), pages, chunks, fileHash, textHash)
        return FileImportResult(id, refId, deduplicated = false)
    }

    /** Indexes a local Folio/Moxue notebook (outline, text boxes, sticky notes, cached handwriting) into SQLite. */
    fun importNotebook(note: Notebook, handwrittenByPage: Map<String, String> = emptyMap()): String {
        val pages = mutableListOf<PageSlice>()
        var count = 0
        val tagLine = note.tags.filter { it.isNotBlank() }.joinToString(" · ")
        note.pages.forEachIndexed { index, page ->
            val parts = mutableListOf<String>()
            if (index == 0 && tagLine.isNotEmpty()) parts += "标签：$tagLine"
            if (page.outline.isNotBlank()) parts += page.outline.trim()
            page.texts.forEach { t -> if (t.text.isNotBlank()) parts += t.text.trim() }
            page.blocks.forEach { b -> if (b.text.isNotBlank()) parts += b.text.trim() }
            handwrittenByPage[page.id]?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
            val merged = parts.joinToString("\n").replace(Regex("[^\\S\\n]+"), " ").trim()
            if (merged.isNotEmpty()) {
                count += merged.length
                checkCourse(count <= 1_500_000,"笔记文字超过 150 万字符，请拆分后关联")
                val label = if (note.infiniteCanvas && note.pages.size == 1) "无限白板" else "第 ${index + 1} 页"
                pages.add(PageSlice(label, merged, page.id, index, page.outline.trim().take(160)))
            }
        }
        val existingId = readableDatabase.rawQuery(
            "SELECT id FROM docs WHERE kind='note' AND ref_id=? LIMIT 1", arrayOf(note.id)
        ).use { if (it.moveToFirst()) it.getString(0) else null }
        if (existingId == null && pages.isEmpty()) {
            val hasInk = note.pages.any { it.strokes.isNotEmpty() || it.images.isNotEmpty() }
            throw CourseImportError(if (hasInk) "没有从图片或手写中识别到文字。请在笔记里添加文字框或大纲后重新关联。"
                else "这本笔记还是空的。请添加内容后再关联。")
        }
        val id = existingId ?: UUID.randomUUID().toString()
        val displayName = note.title.ifBlank { "未命名笔记" }.take(120)
        writeDocument(id, displayName, "note", note.id, note.updatedAt, pages)
        return id
    }

    private fun writeDocument(
        id: String, name: String, kind: String, refId: String, updatedAt: Long, pages: List<PageSlice>,
        preChunked: List<PassageChunk>? = null, contentHash: String = "", textHash: String = "",
    ) {
        val db = writableDatabase
        ensureFingerprints(db)
        val chunks = preChunked ?: chunkSlices(pages)
        db.beginTransaction()
        try {
            db.delete("passages", "doc=?", arrayOf(id))
            db.delete("passage_meta", "doc=?", arrayOf(id))
            db.execSQL("INSERT OR REPLACE INTO docs(id,name,pages,kind,ref_id,updated_at) VALUES(?,?,?,?,?,?)",
                arrayOf<Any>(id, name, pages.size, kind, refId, updatedAt))
            if (contentHash.isNotEmpty() || textHash.isNotEmpty()) {
                db.execSQL("INSERT OR REPLACE INTO doc_fingerprints(doc_id,content_hash,text_hash) VALUES(?,?,?)",
                    arrayOf(id, contentHash, textHash))
            }
            for (chunk in chunks) {
                db.execSQL("INSERT INTO passages(doc,location,body,terms) VALUES(?,?,?,?)",
                    arrayOf(id, chunk.label, chunk.text, terms(chunk.outline + " " + chunk.text).joinToString(" ")))
                db.execSQL("INSERT OR REPLACE INTO passage_meta(doc,location,page_id,page_index,outline) VALUES(?,?,?,?,?)",
                    arrayOf<Any>(id, chunk.label, chunk.pageId, chunk.pageIndex, chunk.outline))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun sources(message: String = "", selectedDocId: String = "", remapped: Map<String, String> = emptyMap()): JSONObject {
        val docs = JSONArray()
        readableDatabase.rawQuery("SELECT id,name,pages,kind,ref_id,updated_at FROM docs ORDER BY updated_at DESC, rowid DESC", null).use {
            while (it.moveToNext()) docs.put(jo(
                "id" to it.getString(0),
                "name" to it.getString(1),
                "pages" to it.getInt(2),
                "kind" to (it.getString(3) ?: "file"),
                "refId" to (it.getString(4) ?: ""),
                "updatedAt" to it.getLong(5),
            ))
        }
        val spaces = JSONArray()
        readableDatabase.rawQuery("SELECT id,name,doc_ids FROM spaces ORDER BY rowid DESC", null).use {
            while (it.moveToNext()) {
                val ids = runCatching { JSONArray(it.getString(2)) }.getOrElse { JSONArray() }
                spaces.put(jo("id" to it.getString(0), "name" to it.getString(1), "ids" to ids))
            }
        }
        return jo("type" to "sources", "docs" to docs, "spaces" to spaces, "message" to message, "select" to selectedDocId).apply {
            if (remapped.isNotEmpty()) put("remapped", JSONObject(remapped))
        }
    }

    fun readPassage(docId: String, location: String): JSONObject? {
        val sql = "SELECT d.id,d.name,d.kind,d.ref_id,p.location,p.body,COALESCE(m.page_id,''),COALESCE(m.page_index,-1) " +
            "FROM passages p JOIN docs d ON d.id=p.doc " +
            "LEFT JOIN passage_meta m ON m.doc=p.doc AND m.location=p.location " +
            "WHERE p.doc=? AND p.location=? LIMIT 1"
        return readableDatabase.rawQuery(sql, arrayOf(docId, location)).use { c ->
            if (!c.moveToFirst()) null
            else jo(
                "docId" to c.getString(0),
                "name" to c.getString(1),
                "kind" to (c.getString(2) ?: "file"),
                "noteId" to (c.getString(3) ?: ""),
                "location" to c.getString(4),
                "text" to c.getString(5),
                "pageId" to c.getString(6),
                "pageIndex" to c.getInt(7),
            )
        }
    }

    fun search(ids: List<String>, query: String, overview: Boolean, scope: String = "overview", maxItems: Int = 0): JSONArray =
        searchWithMeta(ids, query, overview, scope, maxItems).first

    fun searchWithMeta(
        ids: List<String>, query: String, overview: Boolean, scope: String = "overview", maxItems: Int = 0,
    ): Pair<JSONArray, Int> {
        require(ids.size in 1..12)
        val skip = setOf("如何","什么","这个","一下","请问","怎么","为什","解释","根据","资料","课件","的是","哪些","帮我","整理","一下","可以")
        val keys = terms(query.take(500)).filter { it !in skip }
            .filter { it.length > 1 || query.trim().length == 1 || it.first().code < 128 }.take(48).toList()
        val results = JSONArray()
        val browseScope = scope.lowercase().trim()
        val isBrowse = overview || browseScope in setOf("start", "middle", "end", "all")
        if (!isBrowse && keys.isEmpty()) return results to 0
        val match = if (isBrowse) "" else " AND p.terms MATCH ?"
        val args = if (isBrowse) ids else ids + keys.joinToString(" OR ") { "\"$it\"" }
        val marks = ids.joinToString(",") { "?" }
        // Keep hit masks, not the bodies of up to 12 large documents, in the ranking pass.
        data class Hit(val doc: String, val location: String, val mask: Long, val bonus: Double)
        val groups = linkedMapOf<String, MutableList<Hit>>()
        val df = IntArray(keys.size)
        val exact = query.trim().take(500).lowercase()
        var total = 0
        val columns = if (isBrowse) "p.doc,p.location" else "p.doc,p.location,p.body,m.outline"
        val sql = "SELECT $columns FROM passages p " +
            (if (isBrowse) "" else "LEFT JOIN passage_meta m ON m.doc=p.doc AND m.location=p.location ") +
            "WHERE p.doc IN ($marks)$match ORDER BY p.rowid"
        readableDatabase.rawQuery(sql, args.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                val doc = c.getString(0)
                val location = c.getString(1)
                var mask = 0L
                var bonus = 0.0
                if (!isBrowse) {
                    val heading = (location + " " + c.getString(3).orEmpty()).lowercase()
                    val body = c.getString(2).lowercase()
                    keys.forEachIndexed { i, key ->
                        val titleHit = key in heading
                        if (titleHit || key in body) {
                            mask = mask or (1L shl i)
                            df[i]++
                        }
                        if (titleHit) bonus += 1.8
                    }
                    if (exact.length >= 2 && (exact in body || exact in heading)) bonus += 24.0
                }
                groups.getOrPut(doc) { mutableListOf() }.add(Hit(doc, location, mask, bonus))
                total++
            }
        }
        if (total == 0) return results to 0
        val weights = DoubleArray(keys.size) { i ->
            ln(1.0 + (total + 1.0) / (df[i] + 1.0)) * (1.0 + .35 * keys[i].length)
        }
        val cap = when {
            browseScope == "all" -> (if (maxItems > 0) maxItems else 36).coerceIn(1, 48)
            maxItems > 0 -> maxItems.coerceIn(1, 12)
            browseScope in setOf("start", "middle", "end") -> 12
            else -> maxOf(6, ids.size)
        }
        if (browseScope == "all") {
            for (group in groups.values) {
                for (hit in group) {
                    readPassage(hit.doc, hit.location)?.let { results.put(it) }
                    if (results.length() >= cap) return results to total
                }
            }
            return results to total
        }
        val ranked = groups.values.map { group ->
            if (isBrowse) {
                val n = minOf(group.size, (cap + groups.size - 1) / groups.size)
                when (browseScope) {
                    "start" -> group.take(n).map { 1.0 to it }
                    "end" -> group.takeLast(n).map { 1.0 to it }
                    "middle" -> {
                        val start = ((group.size - n) / 2).coerceAtLeast(0)
                        group.subList(start, (start + n).coerceAtMost(group.size)).map { 1.0 to it }
                    }
                    else -> List(n) { 1.0 to group[it * (group.size - 1) / maxOf(1, n - 1)] }
                }
            } else group.map { hit ->
                var score = hit.bonus
                for (i in weights.indices) if ((hit.mask and (1L shl i)) != 0L) score += weights[i]
                score to hit
            }.sortedByDescending { it.first }.take(cap)
        }
        for (i in 0 until cap) {
            for ((_, hit) in ranked.mapNotNull { it.getOrNull(i) }.sortedByDescending { it.first }) {
                readPassage(hit.doc, hit.location)?.let { results.put(it) }
                if (results.length() >= cap) return results to total
            }
        }
        return results to total
    }

    override fun memories(limit: Int, offset: Int) = DeckStore(readableDatabase).memories(limit, offset)

    fun bindPractice(practiceId: String, cardId: String, paperId: String = "", index: Int = -1) =
        DeckStore(writableDatabase).bindPractice(practiceId, cardId, paperId, index)

    fun recordPractice(outcome: PracticeOutcome): Boolean =
        DeckStore(writableDatabase).recordPractice(outcome).also { if (it) changed() }

    /** Native-only. A repeated check updates the explanation but keeps the existing schedule. */
    override fun archive(report: InkReport, current: InkVersion): String =
        archiveWithRegion(report, current, null, null)

    // A check includes the learner's work. Keep its exact crop on the reverse side only.
    // It must never become a front image for a new model request or a stale page capture.
    internal fun archiveWithRegion(
        report: InkReport, current: InkVersion, jpeg: String?, region: InkRect?, aid:String="",
    ): String {
        require(report.canArchive(current))
        val archive = requireNotNull(report.archive)
        val q = current.question
        val key = JSONArray(listOf(q.noteId,q.pageId,q.questionId)).toString()
        val id = "coach-" + UUID.nameUUIDFromBytes(key.toByteArray())
        val errors = report.independentErrors
        val tags = coachMathPreview(errors.map { it.knowledgeTag }.distinct().joinToString(" · "),150)
        val answer = errors.joinToString("\n\n",prefix = archive.summary + "\n\n") {
            "第 ${it.box.step} 步 · ${it.shortTip}\n${it.detail}"
        }
        val card = jo("question" to report.stem, "answer" to answer, "problemType" to archive.problemType,
            "tags" to tags, "mistake" to archive.mistakeTags.joinToString(" · "),
            "mistakeTags" to JSONArray(archive.mistakeTags),
            "correction" to CorrectionMemory.paper(report),
            "suggestion" to archive.mistakeTags.joinToString(" · ").take(180),
            "observation" to errors.joinToString(" · "){"第 ${it.box.step} 步 ${it.shortTip}"}.take(240),
            "aid" to aid,
            "origin" to jo("noteId" to q.noteId,"pageId" to q.pageId,"questionId" to q.questionId,"pageIndex" to -1))
        if (region != null) {
            val origin = card.getJSONObject("origin")
            origin.put("area", JSONArray(listOf(region.left, region.top, region.right, region.bottom)))
            origin.put("steps", JSONArray(errors.map {
                val b = it.box.bounds
                jo("step" to it.box.step, "area" to JSONArray(listOf(b.left, b.top, b.right, b.bottom)))
            }))
            archivePicture(jpeg)?.let { image ->
                card.put("images", JSONArray().put(jo("src" to image, "back" to true)))
            }
        }
        return DeckStore(writableDatabase).collect(card, id, archive.summary).also { changed() }
    }

    fun saveFocus(plan:FocusPlan, paper:JSONObject):JSONObject {
        val db=writableDatabase
        return db.deckTransaction {
            val library=FocusLibrary(db)
            require(focusSelection(library.targets(),plan.targets.map { it.key })==plan.targets)
            val known=library.known().toMutableSet()
            for(item in paper.getJSONArray("items").items()) if(!known.add(FocusRules.fingerprint(item.getString("question")))){
                item.remove("proof")
                if(item.optString("reviewNote").isBlank())item.put("reviewNote","与本机已有题重复")
            }
            DeckPapers(db).save(paper,focused=true)
        }.also { changed() }
    }

    private fun archivePicture(jpeg: String?): String? {
        if (jpeg == null || !jpeg.startsWith("data:image/jpeg;base64,")) return null
        if (jpeg.length < 1_320_000) return jpeg
        // Leave space below SQLite's CursorWindow limit for math, labels and history.
        val bytes = jpeg.substringAfter(',').bytes64()
        var sample = 2
        while (sample <= 16) {
            val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
            val data = bitmap.forChat(86)
            if (data.length < 1_320_000) return data
            sample *= 2
        }
        return null
    }

    fun handle(d: JSONObject): JSONObject {
        val db = writableDatabase
        val id = d.optString("id")
        when (d.getString("type")) {
            "sources" -> return sources()
            "forget" -> {
                ensureFingerprints(db)
                db.beginTransaction()
                try {
                    db.delete("passages", "doc=?", arrayOf(id))
                    db.delete("passage_meta", "doc=?", arrayOf(id))
                    db.delete("doc_fingerprints", "doc_id=?", arrayOf(id))
                    db.delete("docs", "id=?", arrayOf(id))
                    for (space in sources().getJSONArray("spaces").items()) {
                        val ids = space.getJSONArray("ids")
                        val rest = (0 until ids.length()).map { ids.getString(it) }.filterNot { it == id }
                        if (rest.size != ids.length()) db.execSQL("UPDATE spaces SET doc_ids=? WHERE id=?",
                            arrayOf(JSONArray(rest).toString(), space.getString("id")))
                    }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                return sources("资料已从本机移除")
            }
            "saveSpace" -> {
                val name = d.getString("name").trim().take(48)
                require(name.isNotBlank())
                val arr = d.getJSONArray("ids")
                require(arr.length() in 1..12)
                val allowed = sources().getJSONArray("docs").items().map { it.getString("id") }.toSet()
                val selection = (0 until arr.length()).map { arr.getString(it) }.distinct()
                require(selection.all { it in allowed })
                val ids = JSONArray(selection)
                val sid = id.ifBlank { UUID.randomUUID().toString() }
                db.execSQL("INSERT OR REPLACE INTO spaces(id,name,doc_ids) VALUES(?,?,?)", arrayOf(sid, name, ids.toString()))
                return sources("已保存课程空间「$name」")
            }
            "dropSpace" -> {
                db.delete("spaces", "id=?", arrayOf(id))
                return sources("已删除课程空间")
            }
            "readPassage", "restorePassages", "jumpPassage" -> {
                val refs = d.optJSONArray("refs") ?: JSONArray().put(d)
                require(refs.length() in 1..12)
                val rows = JSONArray()
                for (index in 0 until refs.length()) {
                    val ref = refs.getJSONObject(index)
                    val row = readPassage(ref.getString("docId"), ref.getString("location"))
                    if (row == null || row.optString("pageId") != ref.optString("pageId"))
                        return jo("type" to "libraryError", "text" to "引用已失效，请同步笔记并重新检索")
                    rows.put(row)
                }
                return jo("type" to "passages", "ticket" to d.getString("ticket"), "rows" to rows)
            }
            "retrieve" -> {
                val ids = d.getJSONArray("ids")
                val scope = d.optString("scope", "overview")
                val maxItems = d.optInt("maxItems", 0)
                val (rows, total) = searchWithMeta(List(ids.length()) { ids.getString(it) }, d.getString("query"), d.optBoolean("overview"), scope, maxItems)
                return jo("type" to "matches", "ticket" to d.getString("ticket"), "rows" to rows, "total" to total, "scope" to scope)
            }
            "focusIndex", "focusCheck", "deckIndex", "deckDetail", "deckEdit", "deckLog", "deckSavePaper", "deckGetPaper" -> {
                val reply = DeckStore(db).handle(d)
                if (reply.optBoolean("ok") && d.optString("type") in listOf("deckEdit", "deckLog", "deckSavePaper","focusCheck"))
                    changed()
                return reply
            }
            "collect" -> {
                val savedId=DeckStore(db).collect(d.getJSONObject("card"))
                d.put("savedCard",savedId)
                changed()
            }
            "dropCard" -> if (db.delete("cards", "id=?", arrayOf(id)) > 0) changed()
            "readCard" -> db.rawQuery("SELECT payload FROM cards WHERE id=?", arrayOf(id)).use {
                check(it.moveToFirst())
                return jo("type" to "review", "id" to id, "card" to JSONObject(it.getString(0)))
            }
            "grade" -> {
                DeckStore(db).grade(id, d.getString("grade"))
                changed()
            }
            "deck" -> Unit
            else -> error("unsupported")
        }
        val today = studyToday()
        val list = JSONArray()
        db.rawQuery("SELECT id,title,tags,schedule FROM cards ORDER BY rowid DESC", null).use {
            while (it.moveToNext()) list.put(jo("id" to it.getString(0), "title" to it.getString(1),
                "tags" to it.getString(2), "days" to ((SpacedRepetition.decode(it.getString(3))?.due ?: today) - today)))
        }
        return jo("type" to "deck", "cards" to list, "saved" to (d.optString("type") == "collect"),"savedCard" to d.optString("savedCard"))
    }
}
