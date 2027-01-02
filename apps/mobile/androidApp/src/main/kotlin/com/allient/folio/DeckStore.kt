package com.allient.folio

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.roundToInt

/** Pure-Kotlin card summary extractor so list view & JVM tests stay fast and image-free. */
internal object MistakeCardSummary {
    private val genericObservation = Regex("^(?:问答收录|附图收录|主动收藏|拍题批改|图片问答收录|收进错题集|旧版错题|答题区留白)")
    private val assistedAids = setOf("动笔前看提示", "选方法时求助", "中途看提示", "看过解析")

    fun compact(raw: String, limit: Int): String =
        raw.replace(Regex("\\s+"), " ").trim().take(limit)

    fun wrongStep(correctionReason: String, mistake: String, observation: String): String {
        val candidate = correctionReason.ifBlank { mistake }.ifBlank {
            observation.takeIf { it.isNotBlank() && !genericObservation.containsMatchIn(it.trim()) }.orEmpty()
        }
        return compact(candidate, 120)
    }

    fun fixTip(memo: String, correctionFix: String): String =
        compact(memo.ifBlank { correctionFix }, 140)

    fun mastery(
        lastCheckPassed: Boolean,
        wrongCount: Int,
        againCount: Int,
        lapses: Int,
        helpCount: Int,
        aid: String,
        due: Boolean,
        reps: Int,
    ): String = when {
        lastCheckPassed -> "mastered"
        wrongCount > 0 || againCount > 0 || lapses > 0 || helpCount > 0 || aid in assistedAids -> "weak"
        !due && reps > 0 -> "mastered"
        else -> "todo"
    }
}

private val editLimits = mapOf(
    "subject" to 32, "section" to 48, "source" to 80, "tags" to 150,
    "problemType" to 80, "mistake" to 600,
    "pauseAuto" to 1, "previousPause" to 1,
    "previousCause" to 24, "previousMinor" to 24, "hasPrevious" to 1,
    "method" to 32, "cause" to 24, "minor" to 24, "aid" to 24, "memo" to 180,
)

internal fun JSONObject.deckText(key: String, limit: Int): String {
    if (!has(key)) return ""
    val value = requireNotNull(opt(key) as? String).trim()
    require(value.length <= limit && '\u0000' !in value)
    return value
}

private fun JSONObject.labels(strict: Boolean = false): JSONObject {
    val fields = JSONObject()
    for ((key, limit) in editLimits) {
        if (strict && !has(key)) continue
        fields.put(key, if (strict) deckText(key, limit) else optString(key).trim().take(limit))
    }
    if (!strict || has("mistakeTags")) {
        val tags = optJSONArray("mistakeTags")
        if (strict && has("mistakeTags")) require(tags != null && tags.length() <= 8)
        val list = List(minOf(8, tags?.length() ?: 0)) { index ->
            val tag = tags?.opt(index) as? String
            if (strict) require(tag != null && tag.length <= 32)
            tag.orEmpty().trim().take(32)
        }.filter { it.isNotEmpty() }.distinct()
        fields.put("mistakeTags", JSONArray(list))
    }
    for (k in listOf("cause","minor")) require(fields.optString(k).let { it.isBlank() || it in FocusRules.causes })
    require(fields.optString("aid").let { it.isBlank() || it in FocusRules.stages })
    return fields
}

private fun JSONObject.combine(fields: JSONObject) = apply {
    fields.keys().forEach { key -> put(key, fields.get(key)) }
}

private fun JSONObject.topics() = optString("tags").split('·', ',', '，', '、', ';', '；', '\n')
    .map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(8)

/** Old native IDs are stable per question. Never merge by truncated title, page alone or label. */
private fun identity(card: JSONObject, nativeKey: String = ""): String {
    val origin = card.optJSONObject("origin")
    val hash = MessageDigest.getInstance("SHA-256")
    fun add(value: String) {
        val bytes = value.toByteArray()
        hash.update("${bytes.size}:".toByteArray())
        hash.update(bytes)
    }
    add(nativeKey)
    add(origin?.optString("noteId").orEmpty())
    add(origin?.optString("pageId").orEmpty())
    // A pair of identical blank areas on one page are different questions.
    // Archived native cards already have a question key, preserving V11 identities.
    if(nativeKey.isBlank()) origin?.optJSONArray("area")?.let { add(it.toString()) }
    add(card.optString("question").trim())
    for (image in card.optJSONArray("images")?.items().orEmpty()) {
        add(image.optString("src"))
        add(image.optBoolean("back").toString())
    }
    return hash.digest().joinToString("") { "%02x".format(it) }
}

internal inline fun <T> SQLiteDatabase.deckTransaction(block: () -> T): T {
    beginTransaction()
    try {
        val result = block()
        setTransactionSuccessful()
        return result
    } finally { endTransaction() }
}

internal class DeckStore(private val db: SQLiteDatabase) {
    private val papers = DeckPapers(db)

    /** Called inside SQLiteOpenHelper's creation/upgrade transaction. Keep the v1/v2 cards row intact. */
    fun create() {
        db.execSQL("""CREATE TABLE card_meta(
            card_id TEXT PRIMARY KEY, subject TEXT NOT NULL, section TEXT NOT NULL,
            fields TEXT NOT NULL, edits TEXT NOT NULL, identity_key TEXT NOT NULL)""")
        db.execSQL("CREATE INDEX card_categories ON card_meta(subject,section)")
        db.execSQL("CREATE INDEX card_identity ON card_meta(identity_key)")
        db.execSQL("""CREATE TABLE card_events(
            id INTEGER PRIMARY KEY AUTOINCREMENT, card_id TEXT NOT NULL, at INTEGER NOT NULL,
            kind TEXT NOT NULL, grade TEXT NOT NULL, result TEXT NOT NULL, summary TEXT NOT NULL,
            mistake TEXT NOT NULL, paper_id TEXT NOT NULL, item_index INTEGER NOT NULL, snapshot TEXT)""")
        db.execSQL("CREATE INDEX card_history ON card_events(card_id,id)")
        // A null snapshot for the newest collection points to cards.payload. Only duplicate large
        // pictures when the underlying payload actually changes, never on each grade or application start.
        db.execSQL("""CREATE TRIGGER freeze_card BEFORE UPDATE OF payload ON cards
            WHEN OLD.payload IS NOT NEW.payload BEGIN
            UPDATE card_events SET snapshot=OLD.payload WHERE card_id=OLD.id AND snapshot IS NULL
                AND kind IN ('collect','archive','legacy');
            END""")
        papers.create()
        db.execSQL("""CREATE TRIGGER delete_card AFTER DELETE ON cards BEGIN
            DELETE FROM card_events WHERE card_id=OLD.id;
            DELETE FROM card_meta WHERE card_id=OLD.id;
            DELETE FROM deck_practice WHERE card_id=OLD.id;
            UPDATE deck_items SET card_id='' WHERE card_id=OLD.id;
            END""")
        db.rawQuery("SELECT id,payload FROM cards ORDER BY rowid", null).use { rows ->
            while (rows.moveToNext()) {
                val id = rows.getString(0)
                // Some early cards have only a title or a partial payload. Keep even those rows.
                val card = runCatching { JSONObject(rows.getString(1)) }.getOrDefault(JSONObject())
                val key = identity(card, id.takeIf { it.startsWith("coach-") }.orEmpty())
                index(id, card, JSONObject(), key)
                event(id, "legacy", "旧版错题", mistake = card.optString("mistake"), at = 0)
            }
        }
    }

    internal fun restoreIndex(id: String, card: JSONObject, edits: JSONObject, native: Boolean) {
        index(id, card, edits.labels(strict = true), identity(card, if (native) id else ""))
    }

    private fun index(id: String, card: JSONObject, edits: JSONObject, key: String) {
        val fields = card.labels()
        val evidence = card.optJSONObject("correction")
        // Only derive these compact, non-editable fields from a saved card/correction.
        evidence?.let {
            fields.put("autoCause",it.optString("category").takeIf { c -> c in CorrectionMemory.weights }.orEmpty())
            val topic=it.optString("topic").take(60)
            if(!edits.has("tags") || topic in fields.topics()) fields.put("firstTopic",topic)
        }
        val wrongStep = MistakeCardSummary.wrongStep(
            evidence?.optString("reason").orEmpty(),
            fields.optString("mistake"),
            card.optString("observation"),
        )
        if (wrongStep.isNotEmpty()) fields.put("wrongStep", wrongStep)
        val fixTip = MistakeCardSummary.fixTip(fields.optString("memo"), evidence?.optString("fix").orEmpty())
        if (fixTip.isNotEmpty()) fields.put("fixTip", fixTip)
        val hasImage = card.optJSONArray("images")?.let { arr ->
            (0 until arr.length()).any { arr.optJSONObject(it)?.optString("src").orEmpty().isNotBlank() }
        } == true
        if (hasImage) fields.put("hasImage", "1")
        db.execSQL("INSERT OR REPLACE INTO card_meta VALUES(?,?,?,?,?,?)", arrayOf(
            id, fields.getString("subject"), fields.getString("section"), fields.toString(), edits.toString(), key,
        ))
    }

    private fun event(
        id: String, kind: String, summary: String, mistake: String = "", grade: String = "",
        result: String = "", paperId: String = "", index: Int = -1, at: Long = System.currentTimeMillis(),
    ) {
        db.execSQL("""INSERT INTO card_events(card_id,at,kind,grade,result,summary,mistake,paper_id,item_index)
            VALUES(?,?,?,?,?,?,?,?,?)""", arrayOf<Any?>(
            id, at, kind, grade, result, summary.take(600), mistake.take(600), paperId, index,
        ))
    }

    private fun stored(id: String) = db.rawQuery("SELECT payload FROM cards WHERE id=?", arrayOf(id)).use {
        require(it.moveToFirst())
        JSONObject(it.getString(0))
    }

    private fun write(id: String, card: JSONObject, edits: JSONObject, key: String, fresh: Boolean) {
        val payload = card.toString()
        require(payload.toByteArray().size < 1_800_000)
        val question = card.optString("question").trim()
        val title = coachMathPreview(question, 80)
        val labels = listOf(card.optString("problemType").take(80), card.optString("tags").take(150))
            .filter { it.isNotBlank() }.joinToString(" · ")
        if (fresh) {
            require(title.isNotBlank())
            db.execSQL("INSERT INTO cards(id,title,tags,payload,schedule) VALUES(?,?,?,?,'')",
                arrayOf(id, title, labels, payload))
        } else {
            db.execSQL("UPDATE cards SET tags=?,payload=? WHERE id=?", arrayOf(labels, payload, id))
        }
        index(id, card, edits, key)
    }

    private fun existing(key: String, card: JSONObject, native: Boolean): Pair<String, JSONObject>? {
        val sql = "SELECT card_id,edits,fields FROM card_meta WHERE identity_key=? ORDER BY rowid"
        return db.rawQuery(sql, arrayOf(key)).use { cursor ->
            var match: Pair<String, JSONObject>? = null
            while (cursor.moveToNext()) {
                val old = JSONObject(cursor.getString(2))
                if (!native && listOf("subject", "section", "source").any {
                    old.optString(it).isNotEmpty() && card.optString(it).isNotEmpty() &&
                        old.optString(it) != card.optString(it)
                }) continue
                // Multiple indistinguishable legacy copies are not permission to overwrite either one.
                if (match != null) return@use null
                match = cursor.getString(0) to JSONObject(cursor.getString(1))
            }
            match
        }
    }

    fun collect(input: JSONObject, nativeKey: String = "", summary: String = ""): String = db.deckTransaction {
        val native = nativeKey.isNotBlank()
        val card = JSONObject()
        for (key in listOf("question", "answer", "origin", "images", "widgets", "observation", "suggestion")) {
            if (input.has(key)) card.put(key, input.get(key))
        }
        require(card.opt("question") is String && card.getString("question").isNotBlank())
        val fields = input.labels(strict = !native)
        val confirmed=fields.optString("cause").isNotEmpty()
        if(confirmed && fields.optString("minor")==fields.optString("cause"))fields.put("minor","")
        card.combine(fields)
        val correction=if(native)input.optJSONObject("correction") else CorrectionMemory.photo(input)
        if(correction!=null){
            card.put("correction",correction)
            if(card.optString("method").isEmpty()) card.put("method",correction.optString("method"))
            if(!native)card.put("observation","拍题批改 · 附本次作答与原图")
        }else if(!native){
            val review=input.optJSONObject("photoReview")
            if(review?.optString("verdict")=="error"){
                val observed=StudyDrafts.clean(review.optString("observed"),220)
                val proposed=StudyDrafts.clean(review.optString("fix"),450)
                val advice=listOfNotNull(observed.takeIf { it.isNotBlank() }?.let { "识别 · $it" },
                    proposed.takeIf { it.isNotBlank() }?.let { "改法待核对 · $it" }).joinToString("\n")
                if(advice.isNotEmpty()){
                    card.put("observation","拍题批改 · 未判错，待核对")
                    card.put("suggestion",listOf(card.optString("suggestion"),advice).filter { it.isNotBlank() }.joinToString("\n"))
                    card.put("answer",(card.optString("answer")+"\n\n"+advice).trim())
                }
            }
        }
        val key = identity(card, nativeKey)
        val match = existing(key, card, native)
        val available = native && db.rawQuery("SELECT 1 FROM cards WHERE id=?", arrayOf(nativeKey)).use { !it.moveToFirst() }
        val id = match?.first ?: if (available) nativeKey else (if (native) "coach-" else "") + UUID.randomUUID()
        val edits = match?.second ?: JSONObject()
        val original = if (match == null) null else card.toString()
        if (original != null) require(original.toByteArray().size < 1_800_000)
        if (match != null) {
            val old = stored(id)
            for (field in listOf("subject", "section", "source", "method", "cause", "minor", "aid", "memo")) {
                if (card.optString(field).isBlank() && old.optString(field).isNotBlank())
                    card.put(field, old.optString(field))
            }
            card.combine(edits)
            // Same collection again is not a new exercise or a new memory. Do keep genuinely changed feedback.
            if (old.toString()==card.toString()) return@deckTransaction id
            // A later hint on the very same image must not erase a recorded correction.
            if(old.has("correction") && !card.has("correction") && !confirmed){
                event(id,"collect","补充收藏 · 保留原批改")
                db.execSQL("UPDATE card_events SET snapshot=? WHERE id=last_insert_rowid() AND card_id=?",arrayOf(original,id))
                return@deckTransaction id
            }
        }
        if(confirmed && match==null)for(field in listOf("cause","minor","aid","method","memo"))
            edits.put(field,card.optString(field))
        write(id, card, edits, key, match == null)
        event(id, if (native) "archive" else "collect", summary.ifBlank { card.optString("observation").take(180).ifBlank { "收进错题集" } },
            fields.optString("mistake"), result = if (native) "wrong" else "")
        // A correction may override a new model label in the current card. Its event must still
        // show what was actually archived at this point, independent of later edits.
        if (original != null && original != card.toString())
            db.execSQL("UPDATE card_events SET snapshot=? WHERE id=last_insert_rowid() AND card_id=?", arrayOf(original, id))
        id
    }

    private fun edit(id: String, request: JSONObject) {
        val card = stored(id)
        val changes = JSONObject(request.toString()).apply { remove("pauseAuto") }.labels(strict = true)
        for(k in listOf("pauseAuto","previousPause","previousCause","previousMinor","hasPrevious"))changes.remove(k)
        val undo=request.optBoolean("undoCause")
        if(undo){
            require(card.optString("hasPrevious")=="1")
            changes.put("cause",card.optString("previousCause")).put("minor",card.optString("previousMinor"))
                .put("pauseAuto",card.optString("previousPause")).put("hasPrevious","")
                .put("previousCause","").put("previousMinor","").put("previousPause","")
        }else if(changes.has("cause")){
            val pause=changes.optString("cause").isBlank() && card.optJSONObject("correction")!=null &&
                (request.optString("pauseAuto")=="1" || request.optBoolean("pauseAuto",!request.has("pauseAuto") && card.optString("pauseAuto")=="1"))
            changes.put("pauseAuto",if(pause)"1" else "")
        }
        if(request.has("revision"))require(revision(id)==request.getString("revision"))
        if(changes.has("cause") && (changes.optString("cause") !in FocusRules.weights ||
                changes.optString("cause")==changes.optString("minor",card.optString("minor"))))changes.put("minor","")
        if(!undo && changes.has("cause") && (changes.optString("cause")!=card.optString("cause") ||
                changes.optString("pauseAuto")!=card.optString("pauseAuto") ||
                changes.optString("minor")!=card.optString("minor"))){
            changes.put("previousPause",card.optString("pauseAuto")).put("previousCause",card.optString("cause")).put("previousMinor",card.optString("minor")).put("hasPrevious","1")
        }
        if (changes.length() == 0) return
        db.rawQuery("SELECT edits,identity_key FROM card_meta WHERE card_id=?", arrayOf(id)).use {
            require(it.moveToFirst())
            val edits = JSONObject(it.getString(0)).combine(changes)
            write(id, card.combine(changes), edits, it.getString(1), false)
        }
        event(id, "edit", listOf(when{
                undo -> "已撤销上次改判"
                !changes.has("cause") -> "已整理"
                card.optString("cause").isNotEmpty() -> "本人确认 · "+card.optString("cause")
                card.optString("pauseAuto")=="1" -> "本人暂不采用自动归类"
                card.optJSONObject("correction")!=null -> "保留批改记录"
                else -> "已清除主因"
            },
            card.optString("minor").takeIf { it.isNotBlank() }?.let { "次因 $it" }.orEmpty(),
            card.optString("subject"), card.optString("section"), card.optString("tags"),
            card.optString("method"),card.optString("aid"),card.optString("memo")).filter { it.isNotBlank() }.joinToString(" · "), card.optString("mistake"))
    }

    private data class Row(
        val id: String, val title: String, val fields: JSONObject, val review: SpacedRepetition.Review?,
        val evidence: ReviewEvidence,
    ) {
        fun memory(): ReviewMemory {
            val tags = fields.getJSONArray("mistakeTags")
            return ReviewMemory(id, fields.getString("problemType"), fields.getString("mistake"), fields.topics(),
                review, List(tags.length()) { tags.getString(it) }, fields.getString("subject"),
                fields.getString("section"), evidence)
        }

        fun summary(today: Int): JSONObject {
            val due = SpacedRepetition.isDue(review, today)
            val wrongStep = fields.optString("wrongStep").ifBlank {
                MistakeCardSummary.wrongStep("", fields.optString("mistake"), "")
            }
            val fixTip = fields.optString("fixTip").ifBlank {
                MistakeCardSummary.fixTip(fields.optString("memo"), "")
            }
            val mastery = MistakeCardSummary.mastery(
                evidence.lastCheckPassed, evidence.wrongCount, evidence.again,
                review?.lapses ?: 0, evidence.helpCount, fields.optString("aid"), due, review?.reps ?: 0,
            )
            return fields.put("id", id).put("title", title).put("topics", JSONArray(fields.topics()))
                .put("wrongStep", wrongStep).put("fixTip", fixTip).put("mastery", mastery)
                .put("days", (review?.due ?: today) - today).put("due", due)
                .put("reps", review?.reps ?: 0).put("lapses", review?.lapses ?: 0)
                .put("archives", evidence.archives).put("selfCount", evidence.selfCount)
                .put("checkedCount", evidence.checkedCount).put("wrongCount", evidence.wrongCount)
                .put("helpCount", evidence.helpCount).put("againCount", evidence.again)
                .put("lastCheckPassed", evidence.lastCheckPassed)
                .put("updatedAt", evidence.updatedAt).put("risk", (10 * evidence.weight(review, today)).roundToInt())
                .put("reason", evidence.reason(due))
        }
    }

    // No payload or historical snapshot enters a list query. Aggregate on indexed card_id, including
    // all attempts, rather than deriving total failures from the spacing algorithm's current streak.
    private fun rows(id: String? = null, filter: JSONObject? = null, limit: Int? = null, offset: Int = 0, windows: Boolean = false): List<Row> {
        val args = mutableListOf<String>()
        val clauses = mutableListOf<String>()
        if (id != null) { clauses.add("c.id=?"); args.add(id) }
        for (key in listOf("subject", "section")) {
            if (filter != null && filter.has(key)) {
                clauses.add("m.$key=?")
                args.add(filter.deckText(key, editLimits.getValue(key)))
            }
        }
        val selection = if (clauses.isEmpty()) "" else clauses.joinToString(" AND ", "WHERE ")
        val page = if (limit == null) "" else "LIMIT $limit OFFSET $offset"
        // Indexed lookups, one snapshot. Never read the image payload or count
        // self ratings, help and uncertain results as checked attempts.
        val periods = if (!windows) "" else {
            val zone = java.time.ZoneId.systemDefault()
            val today = java.time.LocalDate.now(zone)
            fun start(days: Long) = today.minusDays(days).atStartOfDay(zone).toInstant().toEpochMilli()
            fun last(from: Long, until: Long) = """, (SELECT h.result FROM card_events h
                WHERE h.card_id=c.id AND h.kind='checked' AND h.result IN ('correct','wrong')
                AND h.at >= $from AND h.at < $until ORDER BY h.at DESC,h.id DESC LIMIT 1)"""
            last(start(6), System.currentTimeMillis() + 1) + last(start(13), start(6))
        }
        val sql = """SELECT c.id,c.title,m.fields,c.schedule,
            SUM(e.kind IN ('collect','archive','legacy')), SUM(e.kind='self'),
            SUM(e.kind='self' AND e.grade='Again'), SUM(e.kind='checked' AND e.result IN ('correct','wrong')),
            SUM(e.kind='checked' AND e.result='wrong'), SUM(e.kind='help'),
            MAX(CASE WHEN e.kind='checked' AND e.result='correct' THEN e.id ELSE 0 END) >
                MAX(CASE WHEN e.kind IN ('archive','collect','help') OR e.result='wrong' OR e.grade='Again' THEN e.id ELSE 0 END),
            MAX(e.at) $periods
            FROM cards c JOIN card_meta m ON m.card_id=c.id JOIN card_events e ON e.card_id=c.id
            $selection GROUP BY c.rowid ORDER BY c.rowid DESC $page"""
        return db.rawQuery(sql, args.toTypedArray()).use { c ->
            buildList {
                while (c.moveToNext()) add(Row(c.getString(0), c.getString(1).orEmpty(), JSONObject(c.getString(2)),
                    SpacedRepetition.decode(c.getString(3).orEmpty()), ReviewEvidence(
                        c.getInt(4), c.getInt(5), c.getInt(6), c.getInt(7), c.getInt(8),
                        c.getInt(9), c.getInt(10) != 0, c.getLong(11),
                        if (windows) c.getString(12)?.let { it == "correct" } else null,
                        if (windows) c.getString(13)?.let { it == "correct" } else null,
                    )))
            }
        }
    }

    // One GROUP BY for the whole selection, instead of repeating it for every
    // 100-card OFFSET and then loading the deck a second time for titles.
    fun coachSnapshot(windows: Boolean = true) = rows(windows = windows).map { it.memory() to it.title }

    fun memories(limit: Int, offset: Int): List<ReviewMemory> {
        require(limit in 1..100 && offset >= 0)
        return rows(limit = limit, offset = offset).map { it.memory() }
    }

    private fun list(request: JSONObject): JSONObject {
        val today = studyToday()
        val query = request.optString("query").trim().take(120)
        val cards = rows(filter = request).asSequence()
            .filter { !request.optBoolean("dueOnly") || SpacedRepetition.isDue(it.review, today) }
            .filter { row -> query.isEmpty() || row.title.contains(query, true) ||
                editLimits.keys.any { row.fields.optString(it).contains(query, true) } ||
                row.fields.getJSONArray("mistakeTags").toString().contains(query, true) }
            .map { it.summary(today) }
            .sortedWith(compareByDescending<JSONObject> { it.getInt("risk") }.thenByDescending { it.getLong("updatedAt") })
        val result = JSONArray()
        cards.forEach { result.put(it) }
        return jo("cards" to result, "papers" to papers.list(), "today" to today)
    }

    private fun revision(id:String)=db.rawQuery("SELECT MAX(id) FROM card_events WHERE card_id=?",arrayOf(id))
        .use { it.moveToFirst();it.getString(0).orEmpty() }

    private fun detail(id: String, eventId: String = ""): JSONObject {
        val row = rows(id).singleOrNull() ?: throw DeckMissing()
        val card = stored(id).combine(row.summary(studyToday()))
        if (card.optString("question").isBlank()) card.put("question", row.title)
        val events = JSONArray()
        db.rawQuery("""SELECT id,at,kind,grade,result,summary,mistake,paper_id,item_index
            FROM card_events WHERE card_id=? ORDER BY id DESC""", arrayOf(id)).use { c ->
            while (c.moveToNext()) {
                val kind = c.getString(2)
                events.put(jo("id" to c.getString(0), "at" to c.getLong(1), "kind" to kind,
                    "grade" to c.getString(3), "result" to c.getString(4), "summary" to c.getString(5),
                    "mistake" to c.getString(6), "paperId" to c.getString(7), "index" to c.getInt(8),
                    "hasSnapshot" to (kind in listOf("collect", "archive", "legacy"))))
            }
        }
        card.put("revision",events.optJSONObject(0)?.optString("id").orEmpty())
        val result = jo("card" to card, "events" to events)
        if (eventId.isNotEmpty()) {
            db.rawQuery("""SELECT COALESCE(e.snapshot,c.payload) FROM card_events e JOIN cards c ON c.id=e.card_id
                WHERE e.card_id=? AND e.id=? AND e.kind IN ('collect','archive','legacy')""",
                arrayOf(id, eventId)).use {
                require(it.moveToFirst())
                result.put("snapshot", JSONObject(it.getString(0)))
            }
        }
        return result
    }

    private fun log(id: String, kind: String, grade: String, paperId: String = "", index: Int = -1,
                    summary: String = "", expectedReview: String? = null) {
        val review = db.rawQuery("SELECT schedule FROM cards WHERE id=?", arrayOf(id)).use {
            if (!it.moveToFirst()) throw DeckMissing()
            SpacedRepetition.decode(it.getString(0).orEmpty())
        }
        val rating = if (kind == "self" || kind == "checked") SpacedRepetition.Grade.valueOf(grade) else null
        if (paperId.isNotEmpty()) papers.rate(paperId, index, id, rating?.name.orEmpty(), kind, expectedReview)
        if (rating != null) {
            val next = SpacedRepetition.next(review, rating, studyToday())
            db.execSQL("UPDATE cards SET schedule=? WHERE id=?", arrayOf(SpacedRepetition.encode(next), id))
        }
        val result = when {
            rating == null -> ""
            rating == SpacedRepetition.Grade.Again -> "wrong"
            kind == "checked" -> "correct"
            else -> ""
        }
        val text = summary.ifBlank {
            when (kind) {
                "self" -> "个人自评"
                "help" -> "使用提示，待独立重做"
                "uncertain" -> "待核对，不计对错"
                else -> "独立核对"
            }
        }
        event(id, kind, text, grade = rating?.name.orEmpty(), result = result, paperId = paperId, index = index)
    }

    fun grade(id: String, grade: String) = db.deckTransaction { log(id, "self", grade) }

    fun bindPractice(practiceId: String, cardId: String, paperId: String, index: Int) = db.deckTransaction {
        papers.bind(practiceId, cardId, paperId, index)
    }

    private fun checkNumber(d:JSONObject):JSONObject = db.deckTransaction {
        val id=d.getString("id")
        val paper=d.getString("paperId")
        val index=requireNotNull(d.opt("index") as? Int)
        val item=papers.practiceItem(paper,index)?:throw DeckMissing()
        require(item.getString("cardId")==id)
        val answer=d.deckText("value",18).replace('−','-').toInt()
        val proof=checkedExercise(item.getJSONObject("proof"))
        require(item.getString("question")==proof.question)
        val ok=answer==proof.answer
        val helped=papers.wasHelped(id,paper,index)
        val kind=if(helped)"self" else "checked"
        val grade=if(ok)"Good" else "Again"
        val step=item.optString("step")
        log(id,kind,grade,paper,index,(if(helped)"已求助或看过解析" else "本机数值核验")+" · "+step+
            (if(ok)" · 答对" else " · 需巩固"),d.getString("reviewId"))
        jo("correct" to ok,"assisted" to helped,"grade" to grade,"kind" to kind,
            "reviewId" to papers.reviewId(DeckPapers.Binding(id,paper,index)))
    }

    fun recordPractice(outcome: PracticeOutcome): Boolean = db.deckTransaction {
        if (outcome.status !in listOf("passed", "needs_review")) return@deckTransaction false
        val binding = papers.consume(outcome.id) ?: return@deckTransaction false
        if(papers.isReference(binding.paperId,binding.index))return@deckTransaction false
        if(outcome.assisted) log(binding.cardId,"help","",binding.paperId,binding.index,"纸面练习查看提示或解答")
        val helped=papers.wasHelped(binding.cardId,binding.paperId,binding.index)
        log(binding.cardId, if (outcome.checked && !helped) "checked" else "self",
            if (outcome.status == "passed") "Good" else "Again", binding.paperId, binding.index,
            (if(helped)"求助后作答 · " else "")+outcome.summary)
        true
    }

    fun handle(d: JSONObject): JSONObject {
        val type = d.getString("type")
        val id = d.optString("id")
        val result = try {
            val data = when (type) {
                "focusIndex" -> jo("targets" to JSONArray(FocusLibrary(db).targets().map { it.json() }))
                "focusCheck" -> checkNumber(d)
                "deckIndex" -> list(d)
                "deckDetail" -> detail(id, d.optString("eventId"))
                "deckEdit" -> db.deckTransaction { edit(id, d); detail(id) }
                "deckLog" -> db.deckTransaction {
                    val kind = d.getString("kind")
                    require(kind in listOf("self", "help", "uncertain"))
                    val paperId = d.optString("paperId")
                    val index = if (paperId.isEmpty()) -1 else requireNotNull(d.opt("index") as? Int)
                    log(id, kind, d.optString("grade"), paperId, index,
                        if(kind=="help" && d.optBoolean("solution")) "已查看解析，待独立重做" else "",
                        expectedReview = d.optString("reviewId"))
                    detail(id).also {
                        if (paperId.isNotEmpty() && kind == "self")
                            it.put("reviewId", it.getJSONArray("events").getJSONObject(0).getString("id"))
                    }
                }
                "deckSavePaper" -> db.deckTransaction { jo("paper" to papers.save(d.getJSONObject("paper"))) }
                "deckGetPaper" -> jo("paper" to papers.get(id))
                else -> error("unsupported")
            }
            data.put("ok", true)
        } catch (_: DeckAlreadyRated) {
            jo("ok" to false, "stale" to true, "text" to "本题已有新的评分，请核对后再练一次")
        } catch (_: DeckMissing) {
            jo("ok" to false, "text" to "错题或试卷已移除，请刷新列表")
        } catch (_: android.database.sqlite.SQLiteFullException) {
            jo("ok" to false, "text" to "本机存储空间不足，请清理后再试")
        } catch (_: Exception) {
            jo("ok" to false, "text" to "请核对错题和试卷内容，刷新后重试")
        }
        return result.put("type", type).put("ticket", d.opt("ticket") ?: "")
    }
}

internal class DeckMissing : Exception()
