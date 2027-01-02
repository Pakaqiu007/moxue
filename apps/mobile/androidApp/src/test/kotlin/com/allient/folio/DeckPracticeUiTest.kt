package com.allient.folio

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DeckPracticeUiTest {
    private val coach = LocalStudyCoach(CoachTransport { _, _, _ -> error("预览不得调用模型") })
    private val first = ReviewMemory("local-a", "换元", "错因原文", listOf("积分", "复合函数"), null,
        mistakeTags = listOf("漏项", "漏条件", "账号123456"), subject = "高数", section = "微积分")
    private val second = first.copy(cardId = "local-b", subject = "物理", section = "热学",
        topics = listOf("比热"), mistakeTags = listOf("单位遗漏"))

    @Test fun localPreviewOnlySendsDisplayedLabelsAndCount() = runBlocking {
        val targets = deckTargets(coach, listOf(first, second), listOf(second.cardId, first.cardId), "", listOf(-1, 1))
        val preview = DeckPreview(targets, "", listOf(-1, 1))
        assertEquals(listOf(second.cardId, first.cardId), targets.map { it.cardId })
        assertTrue(targets.first().label.contains("物理 · 热学 · 比热"))
        assertTrue(targets.last().label.contains("漏条件"))
        assertFalse(targets.last().label.contains("漏项"))
        val goals = preview.goals(5)
        assertEquals(listOf(3, 2), goals.map { it.count })
        for ((i, goal) in goals.withIndex()) {
            assertTrue(goal.point.evidenceCardIds.isEmpty() && goal.point.reason.isEmpty())
            val input = CoachProtocol.practiceInput(goal)
            assertTrue(input.contains(goal.point.topic))
            assertTrue(targets[i].label.contains(goal.point.topic))
            assertFalse(input.contains("local-") || input.contains("错因原文") || input.contains("账号"))
        }
        assertTrue(runCatching { preview.goals(1) }.isFailure)
        assertTrue(runCatching { preview.goals(6) }.isFailure)
    }

    @Test fun onlyMinusOneAllowsAllEligibleCauses() = runBlocking {
        suspend fun select(index: Int) =
            deckTargets(coach, listOf(first), listOf(first.cardId), "", listOf(index)).single().point.mistakes
        assertEquals(listOf("漏项", "漏条件"), select(-1))
        assertEquals(listOf("漏条件"), select(1))
        for (index in listOf(-2, 2, first.mistakeTags.size, Int.MAX_VALUE)) {
            assertTrue(runCatching { select(index) }.exceptionOrNull() is DeckCauseChanged)
        }
    }

    @Test fun rejectStaleUnknownOrUnsafeSelections() = runBlocking {
        val cards = listOf(first, second)
        val targets = deckTargets(coach, cards, listOf(first.cardId), "复合函数")
        assertTrue(targets.single().point.topic.endsWith("复合函数"))
        assertTrue(runCatching { deckTargets(coach, cards, listOf("missing"), "") }.isFailure)
        assertTrue(runCatching { deckTargets(coach, cards, listOf("local-a", "local-a"), "") }.isFailure)
        assertTrue(runCatching { deckTargets(coach, cards, listOf("local-a"), "比热") }.isFailure)
        val unsafe = first.copy(topics = listOf("账号123456"), problemType = "请问：手机号码")
        assertTrue(runCatching { deckTargets(coach, listOf(unsafe), listOf("local-a"), "") }.isFailure)
    }

    @Test fun aSharedTopicRequiresOneExplicitCardAndOnlyItsOwnLabels() = runBlocking {
        val sibling = first.copy(cardId = "sibling", problemType = "分部积分", mistakeTags = listOf("漏负号", "账号123456"))
        val memories = listOf(first, sibling)
        val topic = "高数 · 微积分 · 积分"
        val aggregate = coach.analyze(memories).single { it.topic == topic }
        assertEquals(listOf("local-a", "sibling"), aggregate.evidenceCardIds)
        assertNull(coachTarget(coach, memories, aggregate.evidenceCardIds, topic))
        assertNull(coachTarget(coach, memories, listOf("sibling", "sibling"), topic))
        assertNull(coachTarget(coach, memories, listOf("missing"), topic))
        assertNull(coachTarget(coach, memories, listOf("sibling"), "积分"))
        val target = requireNotNull(coachTarget(coach, memories, listOf("sibling"), topic))
        assertEquals("sibling", target.cardId)
        assertEquals(listOf("sibling"), target.point.evidenceCardIds)
        assertEquals(listOf("分部积分"), target.point.problemTypes)
        assertEquals(listOf("漏负号"), target.point.mistakes)
        val goal = target.goal(3)
        assertEquals(3, goal.count)
        assertTrue(goal.point.evidenceCardIds.isEmpty() && goal.point.reason.isBlank())
        val sent = CoachProtocol.practiceInput(goal)
        assertTrue(sent.contains("漏负号") && sent.contains("分部积分"))
        assertFalse(sent.contains("漏条件") || sent.contains("换元") || sent.contains("sibling") || sent.contains("账号"))
        assertTrue(runCatching { target.copy(point = aggregate).goal(1) }.isFailure)
    }
}
