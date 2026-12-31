package com.allient.folio

/** Local read model. No chat, question image, worked solution or notebook text. */
internal data class ReviewMemory(
    val cardId:String,
    val problemType:String,
    val mistake:String,
    val topics:List<String>,
    val progress:SpacedRepetition.Review?,
    val mistakeTags:List<String> = emptyList(),
)

internal interface ReviewMemorySource {
    fun memories(limit:Int=100,offset:Int=0):List<ReviewMemory>
}

internal data class WeakPoint(val topic:String,val evidenceCardIds:List<String>,val reason:String, val weight:Double = 1.0, val problemTypes:List<String> = emptyList(), val mistakes:List<String> = emptyList())
internal data class PracticeGoal(val point:WeakPoint,val day:Int,val count:Int)
internal data class PracticeItem(val question:String,val hint:String,val explanation:String)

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
