package com.allient.folio

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class StudyCoachTest {
    private val card = ReviewMemory("secret-id","换元","private mistake",listOf(" 积分 ","积分","ＡＢＣ"),null,listOf("漏项"))
    private val coach = LocalStudyCoach(CoachTransport { _,_,_ -> error("local only") }) { 100 }
    private val row = """{"question":"计算积分","hint":"尝试换元","explanation":"令 u=x+1"}"""

    @Test fun aggregateByTopicAndUniqueCardThenWeightReviewHistory() = runBlocking {
        val easy = card.copy(cardId="easy",topics=listOf("函数"),progress=SpacedRepetition.Review(120,reps=5))
        val hard = card.copy(cardId="hard",topics=listOf("abc"),progress=SpacedRepetition.Review(90,lapses=3))
        val points = coach.analyze(listOf(card,card,easy,hard))
        assertEquals(listOf("abc","积分","函数"),points.map { it.topic })
        assertEquals(listOf("secret-id","hard"),points.first().evidenceCardIds)
        assertEquals(listOf("secret-id"),points[1].evidenceCardIds)
        assertTrue(points.first().weight > points[1].weight)
        assertEquals(listOf("漏项"),points.first().mistakes)
        val plan = coach.plan(points,100,8)
        assertEquals((100..107).toList(),plan.map { it.day })
        assertEquals("abc",plan.first().point.topic)
        assertTrue(plan.count { it.point.topic == "abc" } > plan.count { it.point.topic == "函数" })
    }

    @Test fun noEvidenceAndFallbackToProblemType() = runBlocking {
        assertTrue(coach.plan(emptyList(),100,3).isEmpty())
        assertEquals("换元",coach.analyze(listOf(card.copy(topics=emptyList()))).single().topic)
        assertTrue(runCatching { coach.plan(emptyList(),100,0) }.isFailure)
    }

    @Test fun practiceSendsOnlyLabelsAndValidatesExactCount() = runBlocking {
        val goal = PracticeGoal(coach.analyze(listOf(card)).first(),100,1)
        val remote = LocalStudyCoach(CoachTransport { system,input,jpeg ->
            assertEquals(CoachProtocol.PRACTICE,system)
            assertNull(jpeg)
            assertTrue(input.contains("漏项") && input.contains("换元"))
            assertFalse(input.contains(card.cardId) || input.contains(card.mistake))
            """{"items":[$row]}"""
        })
        assertEquals("计算积分",remote.generate(goal).single().question)
        val failure = runCatching { remote.generate(goal.copy(count=2)) }.exceptionOrNull()
        assertEquals(InkError.INVALID_RESPONSE,(failure as CoachFailure).error)
    }

    @Test fun invalidPracticeNeverPartiallyAccepted() {
        for (bad in listOf("""{"items":[$row,$row]}""","""{"items":[$row,{}]}""",
            """{"items":[$row,${row.replace("计算积分"," ")}]}""")) {
            assertTrue(runCatching { CoachProtocol.practice(bad,2) }.isFailure)
        }
    }

    @Test fun legacyPracticeHintCannotLeakExplanationOrTriggerAnotherCall() = runBlocking {
        var calls = 0
        val remote = LocalStudyCoach(CoachTransport { _,_,_ ->
            calls++
            """{"items":[{"question":"请解方程","hint":"答案 x=4","explanation":"化简后 x=4"}]}"""
        })
        val point = remote.analyze(listOf(card)).first()
        assertEquals(0,calls)
        val item = remote.generate(PracticeGoal(point,100,1)).single()
        assertFalse(item.question.contains("x=4"))
        assertEquals(InkDirection.GENERAL.prompts[1],item.hint)
        assertEquals("化简后 x=4",item.explanation)
        assertEquals(1,calls)
    }

    @Test fun practiceWriteBackTargetsOnlyUnlockedPageAndHidesAnswer() {
        val page = NotebookPage(id="page")
        val draft = PracticeDraft("book",page.id,PracticeItem("题干","提示","答案"),InkRect(.1f,.2f,.9f,.4f))
        assertTrue(runCatching { draft.insert("other",page,"ink") }.isFailure)
        assertTrue(runCatching { draft.insert("book",page.copy(id="other"),"ink") }.isFailure)
        assertTrue(runCatching { draft.insert("book",page.copy(layers=listOf(page.layers.single().copy(locked=true))),"ink") }.isFailure)
        val after = draft.insert("book",page,"ink")
        assertEquals("题干",after.texts.single().text)
        assertTrue(page.texts.isEmpty())
        assertSame(after,draft.insert("book",after,"ink"))
    }
}
