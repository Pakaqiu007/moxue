package com.allient.folio

/** Local read model. No chat, question image, worked solution or notebook text. */
internal data class ReviewMemory(
    val cardId:String,
    val problemType:String,
    val mistake:String,
    val topics:List<String>,
    val progress:SpacedRepetition.Review?,
    val mistakeTags:List<String> = emptyList(),
    val subject:String = "",
    val section:String = "",
    val evidence:ReviewEvidence = ReviewEvidence(),
)

/** All evidence comes from local events. A self rating can move the due date, never prove a pass. */
internal data class ReviewEvidence(
    val archives: Int = 1,
    val selfCount: Int = 0,
    val again: Int = 0,
    val checkedCount: Int = 0,
    val wrongCount: Int = 0,
    val helpCount: Int = 0,
    val lastCheckPassed: Boolean = false,
    val updatedAt: Long = 0,
    // Last determinate checked result per card in each local calendar window.
    // A missing result is different from a failed attempt.
    val recentPass: Boolean? = null,
    val previousPass: Boolean? = null,
) {
    fun weight(review: SpacedRepetition.Review?, today: Int): Double {
        val losses = maxOf(again, review?.lapses ?: 0).coerceIn(0, 10)
        val due = SpacedRepetition.isDue(review, today)
        val base = 1.0 + losses * .6 + wrongCount.coerceAtMost(10) * 1.2 +
            helpCount.coerceAtMost(5) * .35 + (if (due) .7 else 0.0)
        val verified = if (lastCheckPassed) .45 else 1.0
        return base * verified / (1 + .08 * (review?.reps ?: 0).coerceIn(0, 6))
    }

    fun reason(due: Boolean) = buildList {
        if (archives > 1) add("收题 ${archives} 次")
        if (wrongCount > 0) add("核对出错 ${wrongCount} 次")
        if (again > 0) add("自评再来 ${again} 次")
        if (helpCount > 0) add("求助 ${helpCount} 次")
        if (lastCheckPassed) add("最近独立核对通过")
        else if (checkedCount == 0) add(if (selfCount > 0) "仅有自评，待独立核对" else "待独立核对")
        if (due) add("已到复习日")
    }.joinToString(" · ")
}

internal interface ReviewMemorySource {
    fun memories(limit:Int=100,offset:Int=0):List<ReviewMemory>
}

internal data class WeakPoint(
    val topic: String, val evidenceCardIds: List<String>, val reason: String,
    val weight: Double = 1.0, val problemTypes: List<String> = emptyList(), val mistakes: List<String> = emptyList(),
    val subject: String = "", val trend: String = "", val outcome: String = "",
)
internal data class PracticeGoal(val point:WeakPoint,val day:Int,val count:Int)
internal data class PracticeItem(val question:String,val hint:String,val explanation:String, val reviewNote:String="")

/** Analysis and planning are local. Only generate sends selected topic and category labels. */
internal interface StudyCoach {
    suspend fun analyze(selected:List<ReviewMemory>):List<WeakPoint>
    suspend fun plan(points:List<WeakPoint>,startDay:Int,days:Int):List<PracticeGoal>
    suspend fun generate(goal:PracticeGoal):List<PracticeItem>
}

/** Explicit archive, one card per question. Use the existing grade, delete and review actions. */
internal interface CoachMemory : ReviewMemorySource {
    fun archive(report: InkReport, current: InkVersion): String
}

/** Pure edit for the editor to submit through applyPage after confirmation. */
internal fun interface PracticeWriter {
    fun insert(noteId: String, page: NotebookPage, layerId: String): NotebookPage
}
