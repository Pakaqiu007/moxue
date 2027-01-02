package com.allient.folio

import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/** A local selection bound to the exact, filtered practice labels shown in the WebView. */
internal data class DeckTarget(
    val cardId: String, val subject: String, val section: String, val point: WeakPoint,
) {
    val label: String get() = buildList {
        add(point.topic)
        if (point.problemTypes.isNotEmpty()) add("题型 " + point.problemTypes.joinToString("、"))
        if (point.mistakes.isNotEmpty()) add("错因标签 " + point.mistakes.joinToString("、"))
    }.joinToString(" / ")

    fun goal(count: Int): PracticeGoal {
        require(point.evidenceCardIds.singleOrNull() == cardId && count in 1..5)
        val labels = point.copy(evidenceCardIds = emptyList(), reason = "", weight = 1.0)
        return PracticeGoal(labels, studyToday(), count)
    }

    fun paperItem(item: PracticeItem) = jo(
        "cardId" to cardId, "topic" to point.topic, "reason" to point.reason,
        "question" to item.question, "hint" to item.hint, "explanation" to item.explanation, "reviewNote" to item.reviewNote,
    )
}

internal class DeckCauseChanged : IllegalArgumentException()

internal suspend fun deckTargets(
    coach: StudyCoach, memories: List<ReviewMemory>, ids: List<String>, preferredTopic: String,
    preferredCauses: List<Int> = List(ids.size) { -1 },
): List<DeckTarget> {
    require(ids.size in 1..5 && ids.distinct().size == ids.size && ids.size == preferredCauses.size)
    val byId = memories.associateBy { it.cardId }
    val selected = ids.mapIndexed { index, id ->
        val card = byId.getValue(id)
        val choice = preferredCauses[index]
        if (choice == -1) return@mapIndexed card
        val cause = card.mistakeTags.getOrNull(choice)?.let(::practiceLabel) ?: throw DeckCauseChanged()
        card.copy(mistakeTags = listOf(cause))
    }
    val ranked = coach.analyze(selected)
    return selected.map { memory ->
        // The WebView never provides model text. Its optional filter selects from this card's
        // own topics, and only labels returned by the local analyzer can enter a goal.
        val available = coach.analyze(listOf(memory)).associateBy { it.topic }
        val preferred = practiceLabel(preferredTopic)?.lowercase()?.replace(Regex("\\s+"), " ")
        val key = ranked.firstOrNull {
            it.topic in available && (preferredTopic.isBlank() || it.topic == preferredTopic ||
                it.topic.substringAfterLast(" · ") == preferred)
        }?.topic ?: throw IllegalArgumentException()
        val due = SpacedRepetition.isDue(memory.progress, studyToday())
        val point = available.getValue(key).copy(reason = memory.evidence.reason(due))
        DeckTarget(memory.cardId, memory.subject, memory.section, point)
    }
}

internal data class DeckPreview(
    val targets: List<DeckTarget>, val preferredTopic: String, val preferredCauses: List<Int>,
    val token: String = UUID.randomUUID().toString(),
) {
    fun preview() = jo("preview" to token, "labels" to JSONArray(targets.map { it.label }))

    fun goals(count: Int): List<PracticeGoal> {
        require(count in targets.size..5)
        return targets.mapIndexed { index, target ->
            val size = count / targets.size + if (index < count % targets.size) 1 else 0
            target.goal(size)
        }
    }

    suspend fun generate(coach: StudyCoach, count: Int): JSONObject {
        val items = JSONArray()
        val seen=mutableSetOf<String>()
        var failure:Exception?=null
        for ((index, goal) in goals(count).withIndex()) {
            currentCoroutineContext().ensureActive()
            val target = targets[index]
            val generated = try { coach.generate(goal) }
            catch(e: kotlinx.coroutines.CancellationException){ throw e }
            catch(e: CoachFailure){
                failure=e
                if(e.error in setOf(InkError.INVALID_RESPONSE, InkError.BAD_JSON, InkError.INCOMPLETE))continue
                break
            }
            for (item in generated.take(goal.count)) if(seen.add(FocusRules.fingerprint(item.question))) items.put(target.paperItem(item))
        }
        if(items.length()==0)throw failure ?: CoachFailure(InkError.INVALID_RESPONSE)
        val subject = targets.map { it.subject }.distinct().singleOrNull().orEmpty()
        val section = targets.map { it.section }.distinct().singleOrNull().orEmpty()
        val title = listOf(subject, section).filter { it.isNotBlank() }.joinToString(" · ").take(48)
            .ifBlank { targets.first().point.topic.take(48) }
        val suffix=if(items.length()==count)"" else " · 保留 "+items.length()+" / "+count+" 题"
        return jo("title" to "$title · AI 变式卷$suffix", "mode" to "ai", "subject" to subject,
            "section" to section, "items" to items)
    }
}

/** The topic ranking may have many sources. A single generation must have exactly one. */
internal suspend fun coachTarget(
    coach: StudyCoach, memories: List<ReviewMemory>, ids: List<String>, topic: String,
): DeckTarget? {
    val id = ids.singleOrNull() ?: return null
    val memory = memories.singleOrNull { it.cardId == id } ?: return null
    val point = coach.analyze(listOf(memory)).singleOrNull { it.topic == topic } ?: return null
    return DeckTarget(id, memory.subject, memory.section, point)
}

internal fun coachLabelsMatch(request: JSONObject, target: DeckTarget): Boolean {
    val point = target.point
    fun same(key: String, expected: List<String>): Boolean {
        val labels = request.optJSONArray(key) ?: return false
        return labels.length() == expected.size && expected.indices.all { labels.opt(it) == expected[it] }
    }
    val ids = request.optJSONArray("cardIds") ?: return false
    return ids.length() == 1 && ids.opt(0) == target.cardId && request.optBoolean("confirmed") &&
        request.optString("topic") == point.topic &&
        same("problemTypes", point.problemTypes) && same("mistakes", point.mistakes)
}

// A shelf entry is a session-only shortcut to a paper position. Its ID is never a
// writable attempt ID, so the editor cannot publish a result before SQLite accepts it.
private object CoachSlots {
    data class Link(val binding: DeckPapers.Binding, val reviewId: String = "")
    private val links = mutableMapOf<String, Link>()

    @Synchronized fun remember(binding: DeckPapers.Binding, topic: String, item: PracticeItem): String {
        links.keys.removeAll { CoachPracticeShelf.get(it) == null }
        links.entries.firstOrNull { it.value.binding == binding }?.let { return it.key }
        val rec = CoachPracticeShelf.putAll(topic, listOf(item)).single()
        links[rec.id] = Link(binding)
        return rec.id
    }

    @Synchronized fun link(id: String) = CoachPracticeShelf.get(id)?.let { links[id] }

    @Synchronized fun committed(binding: DeckPapers.Binding, reviewId: String, out: PracticeOutcome): String {
        val id = links.entries.firstOrNull { it.value.binding == binding }?.key ?: return out.id
        CoachPracticeShelf.recordOutcome(out.copy(id = id)) ?: return out.id
        links[id] = Link(binding, reviewId)
        return id
    }
}

internal fun LearningStore.coachPractices(ids: Set<String>? = null): JSONArray {
    val papers = DeckPapers(readableDatabase)
    val result = JSONArray()
    for (rec in CoachPracticeShelf.list()) {
        if (ids != null && rec.id !in ids) continue
        val link = CoachSlots.link(rec.id) ?: continue
        val slot = link.binding
        val row = papers.practiceItem(slot.paperId, slot.index) ?: continue
        if (row.getString("cardId") != slot.cardId) continue
        val current = link.reviewId == row.getString("reviewId")
        result.put(row.put("id", rec.id).put("paperId", slot.paperId).put("index", slot.index)
            .put("status", if (current) rec.status else "pending")
            .put("noteSummary", if (current) rec.summary else "")
            .put("archivedCardId", if (current) rec.archivedCardId else ""))
    }
    return result
}

internal fun LearningStore.saveCoachPractice(target: DeckTarget, generated: List<PracticeItem>): JSONArray {
    require(target.point.evidenceCardIds.singleOrNull() == target.cardId && generated.size in 1..5)
    val items = JSONArray()
    for (item in generated) items.put(target.paperItem(item))
    val paper = jo("mode" to "ai", "title" to target.point.topic + " · 变式练习", "items" to items,
        "subject" to target.subject, "section" to target.section)
    val id = handle(jo("type" to "deckSavePaper", "paper" to paper)).getJSONObject("paper").getString("id")
    // The session shelf lists newest entries first. Keep the paper's question order.
    val ids = generated.indices.reversed().map { i ->
        CoachSlots.remember(DeckPapers.Binding(target.cardId, id, i), target.point.topic, generated[i])
    }
    return coachPractices(ids.toSet())
}

internal fun LearningStore.shelfPractice(id: String): PracticeRecord {
    val slot = CoachSlots.link(id)?.binding ?: throw DeckMissing()
    return paperPractice(slot.paperId, slot.index)
}

/** Always reread the saved variant and issue a fresh, single-use native attempt. */
internal fun LearningStore.paperPractice(paperId: String, index: Int): PracticeRecord {
    val row = DeckPapers(readableDatabase).practiceItem(paperId, index) ?: throw DeckMissing()
    val item = PracticeItem(row.getString("question"), row.getString("hint"), row.getString("explanation"),row.optString("reviewNote"))
    val rec = PracticeRecord(UUID.randomUUID().toString(), row.getString("topic"), item)
    val cardId = row.getString("cardId")
    bindPractice(rec.id, cardId, paperId, index)
    CoachSlots.remember(DeckPapers.Binding(cardId, paperId, index), rec.topic, item)
    return rec
}

internal fun LearningStore.commitPractice(out: PracticeOutcome): JSONObject? {
    val db = writableDatabase
    val papers = DeckPapers(db)
    // Resolve the event version inside the same write transaction. A simultaneous
    // self-rating must never get paired with the verdict from this attempt.
    val (slot, reviewId) = db.deckTransaction {
        val binding = papers.binding(out.id) ?: return@deckTransaction null
        if (!recordPractice(out)) return@deckTransaction null
        binding to if (binding.paperId.isEmpty()) "" else papers.reviewId(binding)
    } ?: return null
    val id = CoachSlots.committed(slot, reviewId, out)
    return jo("type" to "practiceOutcome", "id" to id, "status" to out.status,
        "summary" to out.summary, "archivedCardId" to out.archivedCardId, "checked" to (out.checked && !out.assisted && !papers.wasHelped(slot.cardId,slot.paperId,slot.index)),
        "paperId" to slot.paperId, "index" to slot.index, "cardId" to slot.cardId, "reviewId" to reviewId,
        "grade" to if (out.status == "passed") "Good" else "Again")
}
