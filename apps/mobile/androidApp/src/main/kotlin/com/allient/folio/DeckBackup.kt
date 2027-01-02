package com.allient.folio

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.github.luben.zstd.ZstdOutputStream
import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * A stream of length-prefixed UTF-8 records. One card, event or paper in memory at a time.
 * Never copy the raw database, course text, chat, provider configuration or live practice bindings.
 */
internal class DeckBackup private constructor(val file: File?, val digest: String, val bytes: Long) : Closeable {
    override fun close() {
        file?.let { it.delete(); ScratchFiles.release(it) }
    }

    companion object {
        const val PATH = "deck.bin.zst"
        const val HASH = "deckSha256"
        private const val VERSION = 1
        private const val MAX_RECORD = 4 * 1024 * 1024
        private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }

        /** Legacy archives have neither a deck entry nor a hash. Never silently ignore just one. */
        fun manifestDigest(manifest: JObject, entries: Int): String {
            val digest = manifest.opt(HASH)
            if (digest == null && entries == 0) return ""
            if (entries != 1 || digest !is String || digest.length != 64 ||
                !digest.all { it in '0'..'9' || it in 'a'..'f' })
                throw IOException("Invalid or missing backup deck entry or checksum.")
            return digest
        }

        fun capture(context: Context, checkActive: () -> Unit): DeckBackup {
            val empty = DeckBackup(null, "", 0)
            if (!context.getDatabasePath("learning.db").exists()) return empty
            return LearningStore(context).use { store ->
                val db = store.readableDatabase
                db.deckTransaction {
                    val any = db.rawQuery("SELECT 1 FROM cards UNION ALL SELECT 1 FROM deck_papers LIMIT 1", null)
                        .use { it.moveToFirst() }
                    if (!any) return@deckTransaction empty
                    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
                    val file = ScratchFiles.claim(File(dir, "${UUID.randomUUID()}.partial"))
                    try {
                        val digest = MessageDigest.getInstance("SHA-256")
                        var size = 8L // version plus final zero-length record
                        file.outputStream().use { target ->
                            DataOutputStream(DigestOutputStream(ZstdOutputStream(target, 3), digest)).use { out ->
                                out.writeInt(VERSION)
                                export(db) { row ->
                                    checkActive()
                                    val bytes = row.toString().toByteArray()
                                    require(bytes.size in 1..MAX_RECORD)
                                    out.writeInt(bytes.size)
                                    out.write(bytes)
                                    size += 4 + bytes.size
                                }
                                out.writeInt(0)
                            }
                        }
                        DeckBackup(file, digest.hex(), size)
                    } catch (error: Throwable) {
                        file.delete()
                        ScratchFiles.release(file)
                        throw error
                    }
                }
            }
        }

        private fun export(db: SQLiteDatabase, emit: (JSONObject) -> Unit) {
            db.rawQuery("""SELECT c.id,c.title,c.tags,c.payload,c.schedule,COALESCE(m.edits,'{}')
                FROM cards c LEFT JOIN card_meta m ON c.id=m.card_id ORDER BY c.rowid""", null).use { c ->
                while (c.moveToNext()) emit(jo(
                    "type" to "card", "id" to c.getString(0), "title" to c.getString(1).orEmpty(),
                    "tags" to c.getString(2).orEmpty(), "card" to JSONObject(c.getString(3)),
                    "schedule" to c.getString(4).orEmpty(), "edits" to JSONObject(c.getString(5)),
                ))
            }
            val papers = DeckPapers(db)
            db.rawQuery("SELECT id FROM deck_papers ORDER BY rowid", null).use { c ->
                while (c.moveToNext()) emit(papers.get(c.getString(0)).put("type", "paper"))
            }
            db.rawQuery("""SELECT card_id,at,kind,grade,result,summary,mistake,paper_id,item_index,snapshot
                FROM card_events ORDER BY id""", null).use { c ->
                while (c.moveToNext()) {
                    val event = jo("type" to "event", "id" to c.getString(0), "at" to c.getLong(1),
                        "kind" to c.getString(2), "grade" to c.getString(3), "result" to c.getString(4),
                        "summary" to c.getString(5), "mistake" to c.getString(6), "paperId" to c.getString(7),
                        "index" to c.getInt(8))
                    if (!c.isNull(9)) event.put("snapshot", JSONObject(c.getString(9)))
                    emit(event)
                }
            }
        }

        fun verify(source: InputStream, expected: String, read: (JSONObject) -> Unit = {}) {
            val digest = MessageDigest.getInstance("SHA-256")
            val input = DataInputStream(DigestInputStream(source, digest))
            val links = DeckLinks()
            require(input.readInt() == VERSION)
            while (true) {
                val size = input.readInt()
                if (size == 0) break
                require(size in 1..MAX_RECORD)
                val bytes = ByteArray(size)
                input.readFully(bytes)
                val row = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
                links.check(row)
                read(row)
            }
            require(input.read() == -1 && expected == digest.hex())
            links.finish()
        }

        /** First import creates separate copies. Only a completed import can be reused on replay. */
        fun restore(
            context: Context, source: InputStream, expected: String,
            pages: Map<Pair<String, String>, Pair<String, String>>, restoreReader: () -> Unit,
        ) {
            val changed = LearningStore(context).use { store ->
                val db = store.writableDatabase
                db.deckTransaction {
                    val merge = DeckMerge(db, pages, expected)
                    verify(source, expected, merge::read)
                    restoreReader()
                    merge.changed
                }
            }
            if (changed) LocalBackupStore(context).markChanged()
        }
    }
}

/** Both export verification and restore check references before IDs are remapped. */
private class DeckLinks {
    private val cards = mutableSetOf<String>()
    private val papers = mutableMapOf<String, List<String>>()
    private val history = mutableSetOf<String>()

    fun check(row: JSONObject) {
        val id = row.deckText("id", 256)
        require(id.isNotBlank() && id == row.getString("id"))
        when (row.getString("type")) {
            "card" -> {
                require(cards.add(id))
                row.getJSONObject("card")
                row.getJSONObject("edits")
            }
            "paper" -> {
                val items = row.getJSONArray("items")
                require(id !in papers && items.length() in 1..20)
                papers[id] = List(items.length()) { index ->
                    val parent = items.getJSONObject(index).getString("cardId")
                    require(parent.isEmpty() || parent in cards)
                    parent
                }
            }
            "event" -> {
                require(id in cards)
                val paper = row.getString("paperId")
                val index = requireNotNull(row.opt("index") as? Int)
                require(if (paper.isEmpty()) index == -1 else papers[paper]?.getOrNull(index) == id)
                when (row.getString("kind")) {
                    "legacy", "collect", "archive" -> history.add(id)
                    "edit", "self", "help", "checked", "uncertain" -> require(!row.has("snapshot"))
                    else -> error("Unknown deck event")
                }
                if (row.has("snapshot")) row.getJSONObject("snapshot")
                val grade = row.getString("grade")
                if (grade.isNotEmpty()) SpacedRepetition.Grade.valueOf(grade)
                require(row.getString("result") in listOf("", "correct", "wrong"))
            }
            else -> error("Unknown deck record")
        }
    }

    fun finish() = require(history == cards && (cards.isNotEmpty() || papers.isNotEmpty()))
}

private class DeckMerge(
    private val db: SQLiteDatabase,
    private val pages: Map<Pair<String, String>, Pair<String, String>>,
    private val digest: String,
) {
    private val cards = mutableMapOf<String, String>()
    private val papers = mutableMapOf<String, String>()
    private val newCards = mutableSetOf<String>()
    private val deck = DeckStore(db)
    var changed = false
        private set

    init {
        // Device-local import receipts belong in the same transaction as the rows they identify.
        // They contain no notebook content and never enter the portable deck or its checksum.
        db.execSQL("""CREATE TABLE IF NOT EXISTS deck_restore_ids(
            digest TEXT NOT NULL, kind TEXT NOT NULL, source_id TEXT NOT NULL, local_id TEXT NOT NULL,
            PRIMARY KEY(digest,kind,source_id))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS deck_restored_local ON deck_restore_ids(kind,local_id)")
        db.execSQL("""CREATE TRIGGER IF NOT EXISTS forget_deck_restore AFTER DELETE ON cards BEGIN
            DELETE FROM deck_restore_ids WHERE kind='card' AND local_id=OLD.id;
            END""")
    }

    private fun previous(kind: String, source: String): String? {
        val table = if (kind == "card") "cards" else "deck_papers"
        return db.rawQuery("""SELECT r.local_id FROM deck_restore_ids r JOIN $table t ON t.id=r.local_id
            WHERE r.digest=? AND r.kind=? AND r.source_id=?""", arrayOf(digest, kind, source)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }

    private fun remember(kind: String, source: String, id: String) {
        db.execSQL("INSERT OR REPLACE INTO deck_restore_ids VALUES(?,?,?,?)", arrayOf(digest, kind, source, id))
        changed = true
    }

    private fun card(raw: JSONObject): JSONObject {
        val origin = raw.optJSONObject("origin")
        if (origin != null) {
            val mapped = pages[origin.optString("noteId") to origin.optString("pageId")]
            if (mapped == null) {
                // Never jump from an imported card into a coincidentally matching local document.
                raw.remove("origin")
            } else {
                origin.put("noteId", mapped.first).put("pageId", mapped.second)
            }
        }
        require(raw.toString().toByteArray().size < 1_800_000)
        return raw
    }

    fun read(row: JSONObject) {
        val old = row.getString("id")
        when (row.getString("type")) {
            "card" -> {
                val existing = previous("card", old)
                if (existing != null) {
                    cards[old] = existing
                    return
                }
                val id = (if (old.startsWith("coach-")) "coach-" else "") + UUID.randomUUID()
                cards[old] = id
                newCards.add(old)
                val data = card(row.getJSONObject("card"))
                db.execSQL("INSERT INTO cards VALUES(?,?,?,?,?)", arrayOf(id, row.deckText("title", 256),
                    row.deckText("tags", 512), data.toString(), row.deckText("schedule", 512)))
                deck.restoreIndex(id, data, row.getJSONObject("edits"), old.startsWith("coach-"))
                remember("card", old, id)
            }
            "paper" -> {
                val existing = previous("paper", old)
                val items = row.getJSONArray("items")
                for (index in 0 until items.length()) {
                    val item = items.getJSONObject(index)
                    val parent = item.getString("cardId")
                    if (parent.isNotEmpty()) item.put("cardId", cards.getValue(parent))
                    // Deleting a card clears its paper reference. Reattach only that vacant slot
                    // when a later replay recovers the deleted copy, keeping any local ratings.
                    if (existing != null && parent in newCards) {
                        db.execSQL("UPDATE deck_items SET card_id=? WHERE paper_id=? AND position=? AND card_id=''",
                            arrayOf<Any?>(cards.getValue(parent), existing, index))
                    }
                }
                papers[old] = existing ?: DeckPapers(db).save(row, restoring = true)
                    .getString("id").also { remember("paper", old, it) }
            }
            "event" -> {
                // Preserve all events on the first merge, including identical repeated attempts.
                if (old !in newCards) return
                val kind = row.getString("kind")
                val snapshot = row.optJSONObject("snapshot")?.let { card(it).toString() }
                val grade = row.getString("grade")
                val result = row.getString("result")
                val paper = row.optString("paperId").let { if (it.isEmpty()) "" else papers.getValue(it) }
                db.execSQL("""INSERT INTO card_events(card_id,at,kind,grade,result,summary,mistake,paper_id,item_index,snapshot)
                    VALUES(?,?,?,?,?,?,?,?,?,?)""", arrayOf<Any?>(cards.getValue(old), row.getLong("at"), kind, grade, result,
                    row.deckText("summary", 600), row.deckText("mistake", 600), paper, row.getInt("index"), snapshot))
            }
            else -> error("Unknown deck record")
        }
    }
}
