package com.allient.folio

import java.text.Normalizer
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Only normalized labels are aggregated. The card store remains the authority after grade/delete. */
internal class LocalStudyCoach(
    private val transport: CoachTransport,
    private val today: () -> Int = { studyToday() },
) : StudyCoach {
    private val generating = AtomicBoolean()

    private fun normalized(value: String) = Normalizer.normalize(value,Normalizer.Form.NFKC)
        .trim().replace(Regex("\\s+")," ").lowercase()

    override suspend fun analyze(selected: List<ReviewMemory>): List<WeakPoint> {
        val groups = mutableMapOf<String,MutableList<ReviewMemory>>()
        for (card in selected.distinctBy { it.cardId }) {
            val topics = card.topics.map(::normalized).filter { it.isNotBlank() }.distinct()
            for (topic in topics.ifEmpty { listOf(normalized(card.problemType)) }) {
                if (topic.isNotBlank()) groups.getOrPut(topic) { mutableListOf() }.add(card)
            }
        }
        val day = today()
        return groups.map { (topic,cards) ->
            val due = cards.count { SpacedRepetition.isDue(it.progress,day) }
            val weight = cards.sumOf {
                val r = it.progress
                val difficulty = 1.0 + .6 * (r?.lapses ?: 0).coerceIn(0,10) +
                    (if (SpacedRepetition.isDue(r,day)) .7 else 0.0) +
                    (if (it.mistake.isNotBlank()) .3 else 0.0)
                difficulty / (1 + .35 * (r?.reps ?: 0).coerceIn(0,12))
            }
            WeakPoint(topic,cards.map { it.cardId },"${cards.size} 道错题，$due 道待复习",weight,
                cards.map { it.problemType }.filter { it.isNotBlank() }.distinct().take(3),
                cards.flatMap { it.mistakeTags }.distinct().take(3))
        }.sortedWith(compareByDescending<WeakPoint> { it.weight }.thenBy { it.topic })
    }

    override suspend fun plan(points: List<WeakPoint>, startDay: Int, days: Int): List<PracticeGoal> {
        require(days in 1..90 && startDay <= Int.MAX_VALUE - days)
        val ranked = points.sortedByDescending { it.weight }.distinctBy { normalized(it.topic) }
        if (ranked.isEmpty()) return emptyList()
        val assigned = mutableMapOf<String,Int>()
        return List(days) { day ->
            val point = ranked.maxBy { it.weight / (1 + (assigned[it.topic] ?: 0)) }
            assigned[point.topic] = (assigned[point.topic] ?: 0) + 1
            PracticeGoal(point,startDay + day,if (point.weight >= 3) 2 else 1)
        }
    }

    /** Called only after the user confirms the displayed labels. Never send raw mistakes or IDs. */
    override suspend fun generate(goal: PracticeGoal): List<PracticeItem> {
        val input = CoachProtocol.practiceInput(goal)
        if (!generating.compareAndSet(false,true)) throw CoachFailure(InkError.BUSY)
        try {
            val raw = transport.complete(CoachProtocol.PRACTICE,input,null)
            return try { CoachProtocol.practice(raw,goal.count) }
            catch (_: Exception) { throw CoachFailure(InkError.INVALID_RESPONSE) }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw CoachFailure(InkError.TIMEOUT)
        } catch (e: CancellationException) { throw e }
        catch (e: CoachFailure) { throw e }
        catch (_: Exception) { throw CoachFailure(InkError.TRANSPORT) }
        finally { generating.set(false) }
    }
}

/** Keep the explanation hidden. A single draft can be applied at most once to its intended page. */
internal class PracticeDraft(
    private val targetNote: String, private val targetPage: String, item: PracticeItem,
    area: InkRect,
) : PracticeWriter {
    private val text = InkText(text = item.question, x = area.left, y = area.top, boxWidth = area.width)
    override fun insert(noteId: String, page: NotebookPage, layerId: String): NotebookPage {
        require(targetNote == noteId && targetPage == page.id)
        require(page.layers.any { it.id == layerId && it.visible && !it.locked })
        if (page.texts.any { it.id == text.id }) return page
        return page.copy(texts = page.texts + text.copy(layerId = layerId))
    }
}
