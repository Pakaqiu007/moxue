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

private val words = Regex("[a-z0-9]+|[\\u3400-\\u9fff]+")
private fun terms(text: String) = words.findAll(text.lowercase()).flatMap {
    val s = it.value
    if (s.first().code < 128 || s.length == 1) sequenceOf(s)
    else s.asSequence().map { c -> c.toString() } + s.windowedSequence(2)
}.distinct()

/** Local only. Document bodies stay outside WebView and chat history. */
internal class LearningStore(private val ctx: Context, name: String = "learning.db") :
    SQLiteOpenHelper(ctx, name, null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE docs(id TEXT PRIMARY KEY,name TEXT,pages INTEGER)")
        db.execSQL("CREATE VIRTUAL TABLE passages USING fts4(doc,location,body,terms,notindexed=doc,notindexed=location,notindexed=body)")
        db.execSQL("CREATE TABLE cards(id TEXT PRIMARY KEY,title TEXT,tags TEXT,payload TEXT,schedule TEXT)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    fun importUri(uri: Uri) {
        val cr = ctx.contentResolver
        val name = cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment ?: "资料.txt"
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
                        require(size <= 64 * 1024 * 1024)
                        out.write(buffer, 0, n)
                    }
                }
            }
            importFile(name.takeLast(120), tmp)
        } finally { tmp.delete() }
    }

    fun importFile(name: String, file: File) {
        val pages = mutableListOf<Pair<String,String>>()
        var count = 0
        fun add(label: String, raw: String) {
            val s = raw.replace(Regex("\\s+"), " ").trim()
            count += s.length
            require(count <= 1_500_000)
            if (s.isNotEmpty()) pages.add(label to s)
        }
        when (name.substringAfterLast('.').lowercase()) {
            "pdf" -> {
                PDFBoxResourceLoader.init(ctx.applicationContext)
                PDDocument.load(file, MemoryUsageSetting.setupMixed(8L shl 20)).use { doc ->
                    require(doc.numberOfPages <= 1000 && doc.currentAccessPermission.canExtractContent())
                    object : PDFTextStripper() {
                        val buf = java.io.StringWriter()
                        override fun endPage(page: com.tom_roush.pdfbox.pdmodel.PDPage) {
                            super.endPage(page)
                            add("第 $currentPageNo 页", buf.toString())
                            buf.buffer.setLength(0)
                        }
                        fun extract() = writeText(doc, buf)
                    }.extract()
                }
            }
            "pptx","docx" -> ZipFile(file).use { zip ->
                var budget = 32L shl 20
                fun xml(path: String, event: (XmlPullParser) -> Unit) {
                    val entry = requireNotNull(zip.getEntry(path))
                    require(entry.size in 0..budget)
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
                            "p","br","tab" -> append(' ')
                        }
                    }
                }
                if (name.endsWith(".docx",true)) add("正文",read("word/document.xml"))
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
                    require(order.size <= 1000)
                    order.forEachIndexed { i,path -> add("第 "+(i+1)+" 页",read(path)) }
                }
            }
            "txt","md","json","csv" -> {
                require(file.length() <= 6_000_000)
                val text = file.readBytes().decodeToString(throwOnInvalidSequence = true)
                require('\u0000' !in text)
                add("正文",text)
            }
            else -> error("format")
        }
        require(pages.isNotEmpty())
        val db = writableDatabase
        val id = UUID.randomUUID().toString()
        db.beginTransaction()
        try {
            db.execSQL("INSERT INTO docs VALUES(?,?,?)", arrayOf<Any>(id,name,pages.size))
            for ((where,s) in pages) {
                var start = 0
                while (true) {
                    val end = minOf(start+960,s.length)
                    val part = s.substring(start,end)
                    val label = if (s.length <= 960) where else "$where · 段 "+(start/840+1)
                    db.execSQL("INSERT INTO passages VALUES(?,?,?,?)", arrayOf(id,label,part,terms(part).joinToString(" ")))
                    if (end == s.length) break
                    start += 840
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun sources(message: String = ""): JSONObject {
        val docs = JSONArray()
        readableDatabase.rawQuery("SELECT * FROM docs ORDER BY rowid DESC",null).use {
            while (it.moveToNext()) docs.put(jo("id" to it.getString(0),"name" to it.getString(1),"pages" to it.getInt(2)))
        }
        return jo("type" to "sources","docs" to docs,"message" to message)
    }

    fun search(ids: List<String>, query: String, overview: Boolean): JSONArray {
        require(ids.size in 1..12)
        val skip = setOf("如何","什么","这个","一下","请问","怎么","为什","解释","根据","资料","课件","的是","哪些")
        val keys = terms(query.take(500)).filter { it !in skip }
            .filter { it.length > 1 || query.trim().length == 1 || it.first().code < 128 }.take(48).toList()
        val results = JSONArray()
        if (!overview && keys.isEmpty()) return results
        val match = if (overview) "" else " AND p.terms MATCH ?"
        val args = if (overview) ids else ids + keys.joinToString(" OR ") { "\"$it\"" }
        val marks = ids.joinToString(",") { "?" }
        val sql = "SELECT d.id,d.name,p.location,p.body FROM passages p JOIN docs d ON d.id=p.doc " +
            "WHERE d.id IN ($marks)$match ORDER BY p.rowid"
        val groups = linkedMapOf<String,MutableList<Pair<Int,JSONObject>>>()
        readableDatabase.rawQuery(sql,args.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                val s = c.getString(3)
                val low = s.lowercase()
                val score = if (overview) 1 else keys.sumOf { if (it in low) it.length else 0 } +
                    if (query.trim().lowercase() in low) 100 else 0
                if (score > 0) groups.getOrPut(c.getString(0)) { mutableListOf() }.add(score to
                    jo("name" to c.getString(1),"location" to c.getString(2),"text" to s))
            }
        }
        val cap = maxOf(6,ids.size)
        val sorted = groups.values.map { group ->
            if (!overview) group.sortedByDescending { it.first }
            else {
                val n = minOf(group.size, (cap+groups.size-1)/groups.size)
                List(n) { group[it*(group.size-1)/maxOf(1,n-1)] }
            }
        }
        for (i in 0 until cap) for ((_,row) in sorted.mapNotNull { it.getOrNull(i) }.sortedByDescending { it.first })
            if (results.length() < cap) results.put(row)
        return results
    }

    fun handle(d: JSONObject): JSONObject {
        val db = writableDatabase
        val id = d.optString("id")
        when (d.getString("type")) {
            "sources" -> return sources()
            "forget" -> {
                db.beginTransaction()
                try {
                    db.delete("passages", "doc=?", arrayOf(id))
                    db.delete("docs", "id=?", arrayOf(id))
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                return sources("资料已从本机移除")
            }
            "retrieve" -> {
                val ids = d.getJSONArray("ids")
                val rows = search(List(ids.length()) { ids.getString(it) }, d.getString("query"), d.optBoolean("overview"))
                return jo("type" to "matches", "ticket" to d.getString("ticket"), "rows" to rows)
            }
            "collect" -> {
                val data = d.getJSONObject("card")
                val payload = data.toString()
                require(payload.toByteArray().size < 1_800_000)
                val title = data.getString("question").trim().take(80)
                require(title.isNotBlank())
                db.execSQL("INSERT INTO cards VALUES(?,?,?,?,?)", arrayOf(UUID.randomUUID().toString(), title, data.optString("tags").take(150), payload, ""))
            }
            "dropCard" -> db.delete("cards", "id=?", arrayOf(id))
            "readCard" -> db.rawQuery("SELECT payload FROM cards WHERE id=?", arrayOf(id)).use {
                check(it.moveToFirst())
                return jo("type" to "review", "id" to id, "card" to JSONObject(it.getString(0)))
            }
            "grade" -> db.rawQuery("SELECT schedule FROM cards WHERE id=?", arrayOf(id)).use {
                check(it.moveToFirst())
                val next = SpacedRepetition.next(SpacedRepetition.decode(it.getString(0)),
                    SpacedRepetition.Grade.valueOf(d.getString("grade")), studyToday())
                db.execSQL("UPDATE cards SET schedule=? WHERE id=?", arrayOf(SpacedRepetition.encode(next), id))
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
        return jo("type" to "deck", "cards" to list, "saved" to (d.optString("type") == "collect"))
    }
}
