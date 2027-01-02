package com.allient.folio

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Only a local card reference is stored for an original question. Never duplicate a deck of photos. */
internal class DeckPapers(private val db: SQLiteDatabase) {
    fun create() {
        db.execSQL("""CREATE TABLE deck_papers(id TEXT PRIMARY KEY, title TEXT NOT NULL, mode TEXT NOT NULL,
            subject TEXT NOT NULL, section TEXT NOT NULL, created_at INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE deck_items(paper_id TEXT NOT NULL, position INTEGER NOT NULL,
            card_id TEXT NOT NULL, item TEXT NOT NULL, grade TEXT NOT NULL, kind TEXT NOT NULL,
            PRIMARY KEY(paper_id,position))""")
        db.execSQL("CREATE INDEX deck_card_items ON deck_items(card_id)")
        db.execSQL("""CREATE TABLE deck_practice(id TEXT PRIMARY KEY, card_id TEXT NOT NULL,
            paper_id TEXT NOT NULL, position INTEGER NOT NULL, consumed INTEGER NOT NULL DEFAULT 0)""")
        db.execSQL("CREATE INDEX deck_card_practice ON deck_practice(card_id)")
    }

    fun save(paper: JSONObject, restoring: Boolean = false, focused:Boolean=false): JSONObject {
        val id = UUID.randomUUID().toString()
        val mode = paper.getString("mode")
        require(mode == "local" || mode == "ai")
        val items = paper.getJSONArray("items")
        require(items.length() in 1..20)
        val title = paper.deckText("title", 120).ifBlank { if (mode == "ai") "针对练习" else "错题重练" }
        val created = if (restoring) paper.getLong("createdAt") else System.currentTimeMillis()
        db.execSQL("INSERT INTO deck_papers VALUES(?,?,?,?,?,?)", arrayOf<Any?>(
            id, title, mode, paper.deckText("subject", 32), paper.deckText("section", 48), created,
        ))
        for (index in 0 until items.length()) {
            val raw = items.getJSONObject(index)
            val cardId = raw.getString("cardId")
            if (!restoring || cardId.isNotEmpty()) requireCard(cardId)
            val item = jo("topic" to raw.deckText("topic", 150), "reason" to raw.deckText("reason", 600))
            if (mode == "ai") {
                val question = raw.deckText("question", 1200)
                val explanation = raw.deckText("explanation", 2400)
                val reviewNote=raw.deckText("reviewNote",240)
                require(question.isNotBlank() && (explanation.isNotBlank() || reviewNote.isNotBlank()))
                if(reviewNote.isNotBlank()){
                    require(!raw.has("proof") && (!restoring || raw.optString("grade").isEmpty()))
                    item.put("reviewNote",reviewNote)
                }
                item.put("question", question).put("hint", raw.deckText("hint", 400)).put("explanation", explanation)
            }
            if((restoring || focused) && raw.has("step")){
                require(mode=="ai")
                val cause=raw.deckText("cause",24)
                val step=raw.deckText("step",24)
                require(cause in FocusRules.weights && step in FocusRules.steps(cause,0))
                item.put("step",step).put("cause",cause).put("method",raw.deckText("method",32))
                raw.optJSONObject("proof")?.let { proof->
                    val checked=checkedExercise(proof)
                    require(item.getString("question")==checked.question && item.getString("explanation")==checked.explanation &&
                        item.getString("hint")==checked.hint)
                    item.put("proof",proof)
                }
            }
            val grade = if (restoring) raw.optString("grade") else ""
            val kind = if (restoring) raw.optString("kind") else ""
            if (grade.isNotEmpty()) SpacedRepetition.Grade.valueOf(grade)
            require(kind in listOf("", "self", "checked"))
            db.execSQL("INSERT INTO deck_items VALUES(?,?,?,?,?,?)", arrayOf(
                id, index, cardId, item.toString(), grade, kind,
            ))
        }
        return get(id)
    }

    fun list(id: String? = null): JSONArray {
        val where = if (id != null) "WHERE p.id=?" else ""
        val sql = """SELECT p.id,p.title,p.mode,p.subject,p.section,p.created_at,COUNT(*),SUM(i.grade<>'')
            FROM deck_papers p JOIN deck_items i ON i.paper_id=p.id $where
            GROUP BY p.rowid ORDER BY p.rowid DESC"""
        val result = JSONArray()
        db.rawQuery(sql, id?.let { arrayOf(it) }).use { c ->
            while (c.moveToNext()) result.put(jo(
                "id" to c.getString(0), "title" to c.getString(1), "mode" to c.getString(2),
                "subject" to c.getString(3), "section" to c.getString(4), "createdAt" to c.getLong(5),
                "count" to c.getInt(6), "done" to c.getInt(7),
            ))
        }
        return result
    }

    fun get(id: String): JSONObject {
        val paper = list(id).optJSONObject(0) ?: throw DeckMissing()
        val items = JSONArray()
        db.rawQuery("""SELECT card_id,item,grade,kind,$lastReview FROM deck_items i WHERE paper_id=? ORDER BY position""",
            arrayOf(id)).use { c ->
            while (c.moveToNext()) {
                val cardId = c.getString(0)
                items.put(JSONObject(c.getString(1)).put("cardId", cardId).put("missing", cardId.isEmpty())
                    .put("grade", c.getString(2)).put("kind", c.getString(3))
                    .put("reviewId", c.getString(4).orEmpty()))
            }
        }
        return paper.put("items", items)
    }

    private fun requireCard(cardId: String) {
        if (cardId.isBlank() || !db.rawQuery("SELECT 1 FROM cards WHERE id=?", arrayOf(cardId)).use { it.moveToFirst() })
            throw DeckMissing()
    }

    private fun requireItem(id: String, index: Int, cardId: String) {
        val sql = "SELECT 1 FROM deck_items WHERE paper_id=? AND position=? AND card_id=?"
        require(db.rawQuery(sql, arrayOf(id, index.toString(), cardId)).use { it.moveToFirst() })
    }

    // An event ID changes even when two successive attempts have exactly the same grade.
    // Help events must not invalidate an in-progress self-assessment.
    private val lastReview = """(SELECT e.id FROM card_events e WHERE e.card_id=i.card_id
        AND e.paper_id=i.paper_id AND e.item_index=i.position AND e.kind IN ('self','checked')
        ORDER BY e.id DESC LIMIT 1)"""

    fun reviewId(binding: Binding): String = db.rawQuery(
        "SELECT $lastReview FROM deck_items i WHERE paper_id=? AND position=? AND card_id=?",
        arrayOf(binding.paperId, binding.index.toString(), binding.cardId),
    ).use { if (it.moveToFirst()) it.getString(0).orEmpty() else throw DeckMissing() }

    fun practiceItem(paperId: String, index: Int): JSONObject? = db.rawQuery(
        """SELECT i.card_id,i.item,i.grade,i.kind,$lastReview FROM deck_items i
           JOIN deck_papers p ON p.id=i.paper_id
           WHERE i.paper_id=? AND i.position=? AND i.card_id<>'' AND p.mode='ai'""",
        arrayOf(paperId, index.toString()),
    ).use { c ->
        if (!c.moveToFirst()) null else JSONObject(c.getString(1)).put("cardId", c.getString(0))
            .put("grade", c.getString(2)).put("kind", c.getString(3)).put("reviewId", c.getString(4).orEmpty())
    }

    // Once the hint/solution for this exact item is seen, later repeats are not unfamiliar tests.
    fun wasHelped(cardId:String,paperId:String,index:Int):Boolean=paperId.isNotEmpty() && db.rawQuery(
        "SELECT 1 FROM card_events WHERE card_id=? AND paper_id=? AND item_index=? AND kind='help' LIMIT 1",
        arrayOf(cardId,paperId,index.toString())).use { it.moveToFirst() }

    fun isReference(id:String,index:Int) = id.isNotEmpty() &&
        practiceItem(id,index)?.optString("reviewNote").orEmpty().isNotEmpty()

    fun rate(id: String, index: Int, cardId: String, grade: String, kind: String, expectedReview: String? = null) {
        requireItem(id, index, cardId)
        require(!isReference(id,index))
        if (grade.isBlank()) return
        if (expectedReview != null && reviewId(Binding(cardId, id, index)) != expectedReview) throw DeckAlreadyRated()
        closeAttempts(id, index, cardId)
        db.execSQL("UPDATE deck_items SET grade=?,kind=? WHERE paper_id=? AND position=?",
            arrayOf<Any?>(grade, kind, id, index))
    }

    data class Binding(val cardId: String, val paperId: String, val index: Int)

    private fun closeAttempts(paperId: String, index: Int, cardId: String) {
        db.execSQL("""UPDATE deck_practice SET consumed=1
            WHERE card_id=? AND paper_id=? AND position=? AND consumed=0""",
            arrayOf<Any?>(cardId, paperId, index))
    }

    fun bind(id: String, cardId: String, paperId: String, index: Int) {
        require(id.isNotBlank() && id.length <= 128)
        requireCard(cardId)
        if (paperId.isNotEmpty()) requireItem(paperId, index, cardId) else require(index == -1)
        if (binding(id) == Binding(cardId, paperId, index)) return
        if (paperId.isNotEmpty()) closeAttempts(paperId, index, cardId)
        db.execSQL("INSERT INTO deck_practice(id,card_id,paper_id,position) VALUES(?,?,?,?)",
            arrayOf<Any?>(id, cardId, paperId, index))
    }

    fun binding(id: String) = db.rawQuery(
        "SELECT card_id,paper_id,position FROM deck_practice WHERE id=? AND consumed=0", arrayOf(id),
    ).use { c -> if (c.moveToFirst()) Binding(c.getString(0), c.getString(1), c.getInt(2)) else null }

    fun consume(id: String): Binding? {
        val binding = binding(id) ?: return null
        db.execSQL("UPDATE deck_practice SET consumed=1 WHERE id=?", arrayOf(id))
        return binding
    }
}

internal class DeckAlreadyRated : Exception()
