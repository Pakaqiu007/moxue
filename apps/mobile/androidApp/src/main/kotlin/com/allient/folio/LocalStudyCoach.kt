package com.allient.folio

import java.text.Normalizer
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Reject whole labels, never turn an arbitrary note, URL, identifier or instruction into an excerpt.
private val labelCharacters = Regex("""[\p{L}\p{M}0-9 +()/-]{1,32}""")
private val privateLabel = Regex(
    """\d{4}|[a-z0-9]{18}|https?|www|token|bearer|secret|password|private|api.?key|system|ignore|prompt|sk-|""" +
        """账号|学号|姓名|电话|手机|邮箱|微信|身份证|密码|密钥|地址|学校|班级|忽略|指令|提示词|输出|回答|请问|解答""",
    RegexOption.IGNORE_CASE,
)

internal fun practiceLabel(raw: String): String? {
    val text = Normalizer.normalize(raw, Normalizer.Form.NFKC).trim()
    return text.takeIf {
        labelCharacters.matches(it) && it.any(Char::isLetter) && it.count(Char::isDigit) < 5 &&
            !privateLabel.containsMatchIn(it)
    }
}

// Use the same allow-list for an individual confirmation and the aggregate ranking.
internal fun List<ReviewMemory>.practiceTypes() = mapNotNull { practiceLabel(it.problemType) }.distinct().take(3)
internal fun List<ReviewMemory>.practiceMistakes() =
    flatMap { it.mistakeTags }.mapNotNull(::practiceLabel).distinct().take(3)

/** Only normalized labels are aggregated. The card store remains the authority after grade/delete. */
internal class LocalStudyCoach(
    private val transport: CoachTransport,
    private val today: () -> Int = { studyToday() },
) : StudyCoach {
    private val generating = AtomicBoolean()

    private val spaces = Regex("""\s+""")
    private fun normalized(value: String) = Normalizer.normalize(value,Normalizer.Form.NFKC)
        .trim().replace(spaces," ").lowercase()

    override suspend fun analyze(selected: List<ReviewMemory>): List<WeakPoint> {
        val groups = linkedMapOf<String, MutableList<ReviewMemory>>()
        val subjects = mutableMapOf<String, String>()
        val inferred = mutableMapOf<String, Int>()
        for (card in selected.distinctBy { it.cardId }) {
            val subject = practiceLabel(card.subject)?.let(::normalized)
            val section = practiceLabel(card.section)?.let(::normalized)
            val scope = listOfNotNull(subject ?: "未分科".takeIf { section != null }, section)
            val topics = card.topics.mapNotNull(::practiceLabel)
            val labels = topics.ifEmpty { listOfNotNull(practiceLabel(card.problemType)) }
            for (topic in labels.map(::normalized).distinct()) {
                val key = (scope + topic).joinToString(" · ")
                if (key.length > 80) continue
                groups.getOrPut(key) { mutableListOf() }.add(card)
                subjects[key] = subject.orEmpty()
                if (topics.isEmpty()) inferred[key] = (inferred[key] ?: 0) + 1
            }
        }
        val day = today()
        return groups.map { (topic,cards) ->
            val due = cards.count { SpacedRepetition.isDue(it.progress,day) }
            val weight = cards.sumOf { it.evidence.weight(it.progress, day) }
            val events = cards.map { it.evidence }
            val checked = events.count { it.checkedCount > 0 }
            val passed = events.count { it.lastCheckPassed }
            val recent = events.mapNotNull { it.recentPass }
            val pairs = events.filter { it.recentPass != null && it.previousPass != null }
            val recovered = pairs.count { it.previousPass == false && it.recentPass == true }
            val slipped = pairs.count { it.previousPass == true && it.recentPass == false }
            val reason = buildList {
                add(cards.size.toString() + " 题")
                if (due > 0) add("$due 题到期")
                val wrong = events.sumOf { it.wrongCount }
                if (wrong > 0) add("核对出错 $wrong 次")
                val again = events.sumOf { it.again }
                if (again > 0) add("自评再来 $again 次")
                val help = events.sumOf { it.helpCount }
                if (help > 0) add("求助 $help 次")
                inferred[topic]?.let { add("$it 题按题型归类") }
            }.joinToString(" · ")
            val outcome = when {
                checked == 0 -> "尚无独立核对记录"
                else -> "独立核对 $checked 题，当前通过 $passed 题" +
                    if (checked < 3) " · 样本不足" else ""
            }
            val trend = if (recent.isEmpty()) "近 7 天未核对" else {
                "近 7 天通过 " + recent.count { it } + "/" + recent.size + " 题" +
                    if (pairs.size < 3) " · 与前 7 天同题样本不足"
                    else " · 两周均核对 " + pairs.size + " 题，转对 $recovered，转错 $slipped"
            }
            WeakPoint(topic, cards.map { it.cardId }, reason, weight, cards.practiceTypes(),
                cards.practiceMistakes(), subjects.getValue(topic), trend, outcome)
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
        require(goal.point.topic.split(" · ").all { practiceLabel(it) == it })
        require((goal.point.problemTypes + goal.point.mistakes).all { practiceLabel(it) == it })
        val input = CoachProtocol.practiceInput(goal)
        if (!generating.compareAndSet(false,true)) throw CoachFailure(InkError.BUSY)
        try {
            val raw = transport.complete(CoachProtocol.PRACTICE,input,null)
            return try { CoachProtocol.practice(raw,goal.count) }
            catch (_: Exception) { StudyDrafts.practice(raw,goal.count).ifEmpty { throw CoachFailure(InkError.INVALID_RESPONSE) } }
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
    private val text = InkText(text = formatMathPlain(item.question), x = area.left, y = area.top, boxWidth = area.width)
        .let { draft ->
            // InkText uses a 600-unit page and only wraps at explicit newlines. Keep short
            // questions untouched, and retain the original TeX in PracticeItem for review.
            if (draft.text.length * draft.size <= area.width * 600f) draft else {
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    textSize = draft.size
                    typeface = InkTextTypefaces.typeface(draft)
                }
                draft.copy(text = wrapCoachPlain(draft.text,area.width * 600f) { paint.measureText(it) })
            }
        }
    override fun insert(noteId: String, page: NotebookPage, layerId: String): NotebookPage {
        require(targetNote == noteId && targetPage == page.id)
        require(page.layers.any { it.id == layerId && it.visible && !it.locked })
        if (page.texts.any { it.id == text.id }) return page
        return page.copy(texts = page.texts + text.copy(layerId = layerId))
    }
}
