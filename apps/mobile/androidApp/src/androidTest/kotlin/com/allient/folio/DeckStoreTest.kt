package com.allient.folio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DeckStoreTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private fun isolated(test: (String) -> Unit) {
        val name = "deck-test-${UUID.randomUUID()}"
        try { test(name) } finally { ctx.deleteDatabase(name) }
    }

    private fun LearningStore.call(type: String, vararg params: Pair<String, Any?>): JSONObject {
        val response = handle(jo("type" to type, "ticket" to "local", *params))
        assertEquals(type, response.getString("type"))
        assertEquals("local", response.getString("ticket"))
        assertTrue(response.getBoolean("ok"))
        return response
    }

    private fun LearningStore.collect(stem: String, answer: String, image: String = "") {
        val images = JSONArray()
        if (image.isNotEmpty()) images.put(jo("src" to image, "back" to false))
        handle(jo("type" to "collect", "card" to jo(
            "question" to stem, "answer" to answer, "tags" to "分式 · 通分", "images" to images,
            "origin" to jo("noteId" to "book", "pageId" to "page", "pageIndex" to 0),
        )))
    }

    @Test fun upgradeV2PreservesCardsFtsPageMetadataSpacesAndProgress() = isolated { name ->
        val schedule = SpacedRepetition.encode(SpacedRepetition.Review(100, 5, 2000, 3, 1))
        val payload = jo("question" to "旧题", "answer" to "旧解", "tags" to "积分", "stage" to "阶段一")
        ctx.openOrCreateDatabase(name, 0, null).use { db ->
            db.execSQL("CREATE TABLE docs(id TEXT PRIMARY KEY,name TEXT,pages INTEGER,kind TEXT,ref_id TEXT,updated_at INTEGER)")
            db.execSQL("CREATE VIRTUAL TABLE passages USING fts4(doc,location,body,terms,notindexed=doc,notindexed=location,notindexed=body)")
            db.execSQL("CREATE TABLE passage_meta(doc TEXT,location TEXT,page_id TEXT,page_index INTEGER,outline TEXT,PRIMARY KEY(doc,location))")
            db.execSQL("CREATE TABLE spaces(id TEXT PRIMARY KEY,name TEXT,doc_ids TEXT)")
            db.execSQL("CREATE TABLE cards(id TEXT PRIMARY KEY,title TEXT,tags TEXT,payload TEXT,schedule TEXT)")
            db.execSQL("INSERT INTO docs VALUES('d','旧资料',1,'note','note',1)")
            db.execSQL("INSERT INTO passages VALUES('d','第 1 页','定积分','定积 积分')")
            db.execSQL("INSERT INTO passage_meta VALUES('d','第 1 页','page-1',0,'旧章')")
            db.execSQL("INSERT INTO spaces VALUES('space','课程',?)", arrayOf("""["d"]"""))
            db.execSQL("INSERT INTO cards VALUES('old','旧题','积分',?,?)", arrayOf(payload.toString(), schedule))
            db.version = 2
        }
        repeat(2) {
            LearningStore(ctx, name).use { store ->
                assertEquals(3, store.readableDatabase.version)
                assertEquals("page-1", store.search(listOf("d"), "积分", false).getJSONObject(0).getString("pageId"))
                assertEquals("space", store.sources().getJSONArray("spaces").getJSONObject(0).getString("id"))
                val row = store.call("deckIndex").getJSONArray("cards").getJSONObject(0)
                assertEquals("old", row.getString("id"))
                assertEquals("", row.getString("subject"))
                assertEquals(3, row.getInt("reps"))
                assertEquals(1, row.getInt("lapses"))
                val detail = store.call("deckDetail", "id" to "old")
                assertEquals("阶段一", detail.getJSONObject("card").getString("stage"))
                assertEquals("legacy", detail.getJSONArray("events").items().single().getString("kind"))
                assertEquals(SpacedRepetition.decode(schedule), store.memories().single().progress)
            }
        }
    }

    @Test fun capturesKeepSnapshotsWhileSharedPageOrTitleDoesNotIdentifyAQuestion() = isolated { name ->
        val stem = "相同标题".repeat(24)
        val id = LearningStore(ctx, name).use { store ->
            store.collect(stem + "甲", "旧解", "image1")
            val id = store.memories().single().cardId
            store.call("deckEdit", "id" to id, "subject" to "数学", "section" to "代数", "source" to "练习册",
                "tags" to "约分", "mistake" to "忘记限制", "mistakeTags" to JSONArray().put("漏条件"))
            store.handle(jo("type" to "grade", "id" to id, "grade" to "Good"))
            store.collect(stem + "甲", "新解", "image1")
            store.collect(stem + "甲", "图不同", "image2")
            store.collect(stem + "乙", "题干不同", "image1")
            store.handle(jo("type" to "collect", "card" to jo(
                "question" to stem + "甲", "answer" to "不同科目", "subject" to "物理",
                "images" to JSONArray().put(jo("src" to "image1", "back" to false)),
                "origin" to jo("noteId" to "book", "pageId" to "page"),
            )))
            id
        }
        LearningStore(ctx, name).use { store ->
            assertEquals(4, store.memories().size)
            val index = store.call("deckIndex", "subject" to "数学", "section" to "代数", "query" to "漏条件")
            val card = index.getJSONArray("cards").items().single()
            assertEquals(id, card.getString("id"))
            assertEquals("约分", card.getString("tags"))
            assertEquals("练习册", card.getString("source"))
            assertEquals(2, card.getInt("archives"))
            assertEquals(1, card.getInt("selfCount"))
            assertEquals(0, card.getInt("checkedCount"))
            assertEquals(1, card.getInt("reps"))
            assertFalse(card.has("images") || card.has("answer") || card.has("origin"))
            val detail = store.call("deckDetail", "id" to id)
            val events = detail.getJSONArray("events").items()
            assertEquals(listOf("collect", "self", "edit", "collect"), events.map { it.getString("kind") })
            val latest = store.call("deckDetail", "id" to id, "eventId" to events.first().getString("id"))
            assertEquals("分式 · 通分", latest.getJSONObject("snapshot").getString("tags"))
            val old = events.last().getString("id")
            val snapshot = store.call("deckDetail", "id" to id, "eventId" to old).getJSONObject("snapshot")
            assertEquals("旧解", snapshot.getString("answer"))
            assertEquals("image1", snapshot.getJSONArray("images").getJSONObject(0).getString("src"))
            assertEquals("新解", detail.getJSONObject("card").getString("answer"))
            val other = store.memories().first { it.cardId != id }.cardId
            assertFalse(store.handle(jo("type" to "deckDetail", "id" to other, "eventId" to old)).getBoolean("ok"))
        }
    }

    @Test fun nativeArchiveRetainsEachErrorAndRejectsAStaleReport() = isolated { name ->
        val version = InkVersion(InkQuestion("book", "page", "same-id"), 1)
        val step = InkStepBox(version, 1, InkRect(0f, 0f, 1f, 1f), listOf("s"), 1)
        val overlay = CanvasHintOverlay(step, InkTip.ERROR, "移项符号", "移项需变号", "方程")
        val report = InkReport(version, InkAction.CHECK, "解方程", listOf(overlay),
            InkArchive("移项未变号", "一元方程", listOf("漏负号")), check = InkCheck(InkCheckState.ERRORS))
        LearningStore(ctx, name).use { store ->
            assertTrue(runCatching { store.archive(report, version.copy(revision = 2)) }.isFailure)
            val id = store.archive(report, version)
            store.handle(jo("type" to "grade", "id" to id, "grade" to "Hard"))
            assertEquals(id, store.archive(report.copy(overlays = listOf(overlay.copy(detail = "核对移项"))), version))
            val other = store.archive(report.copy(stem = "另一道题"), version)
            assertNotEquals(id, other)
            assertEquals(2, store.memories().size)
            val events = store.call("deckDetail", "id" to id).getJSONArray("events").items()
            assertEquals(listOf("archive", "self", "archive"), events.map { it.getString("kind") })
            assertEquals(1, store.memories().single { it.cardId == id }.progress?.reps)
            val old = store.call("deckDetail", "id" to id, "eventId" to events.last().getString("id"))
            assertTrue(old.getJSONObject("snapshot").getString("answer").contains("移项需变号"))
            assertTrue(old.getJSONObject("card").getString("answer").contains("核对移项"))
        }
    }

    @Test fun paperLinksAreCheckedAndOnlyNativeChecksCountAsIndependent() = isolated { name ->
        val (cardId, paperId) = LearningStore(ctx, name).use { store ->
            store.collect("题一", "解一")
            val id = store.memories().single().cardId
            store.collect("题二", "解二")
            val other = store.memories().first().cardId
            val items = JSONArray().put(jo("cardId" to id, "topic" to "通分", "question" to "变式",
                "hint" to "考虑公分母", "explanation" to "先通分"))
            val draft = jo("title" to "练习", "mode" to "ai", "items" to items)
            val paper = store.call("deckSavePaper", "paper" to draft).getJSONObject("paper").getString("id")
            val forged = jo("type" to "deckLog", "id" to id, "kind" to "checked", "grade" to "Good")
            assertFalse(store.handle(forged).getBoolean("ok"))
            val wrong = jo("type" to "deckLog", "id" to other, "kind" to "self", "grade" to "Again",
                "paperId" to paper, "index" to 0)
            assertFalse(store.handle(wrong).getBoolean("ok"))
            assertTrue(store.memories().all { it.progress == null })
            items.put(jo("cardId" to "missing"))
            assertFalse(store.handle(jo("type" to "deckSavePaper", "paper" to draft)).getBoolean("ok"))
            assertEquals(1, store.call("deckIndex").getJSONArray("papers").length())
            store.call("deckLog", "id" to id, "kind" to "help")
            store.call("deckLog", "id" to id, "kind" to "uncertain", "grade" to "Good")
            assertNull(store.memories().single { it.cardId == id }.progress)
            store.bindPractice("self", id, paper, 0)
            assertTrue(store.recordPractice(PracticeOutcome("self", "passed", "自评")))
            assertFalse(store.recordPractice(PracticeOutcome("self", "passed", "重放", checked = true)))
            assertEquals(0, store.memories().single { it.cardId == id }.evidence.checkedCount)
            store.bindPractice("check", id, paper, 0)
            id to paper
        }
        LearningStore(ctx, name).use { store ->
            assertTrue(store.recordPractice(PracticeOutcome("check", "needs_review", "漏负号", checked = true)))
            val evidence = store.memories().single { it.cardId == cardId }.evidence
            assertEquals(1, evidence.checkedCount)
            assertEquals(1, evidence.selfCount)
            assertEquals(1, evidence.wrongCount)
            assertEquals(1, evidence.helpCount)
            fun item() = store.call("deckGetPaper", "id" to paperId).getJSONObject("paper").getJSONArray("items").getJSONObject(0)
            assertEquals("checked", item().getString("kind"))
            assertEquals("Again", item().getString("grade"))
            assertEquals("变式", item().getString("question"))
            store.bindPractice("pass", cardId, paperId, 0)
            assertTrue(store.recordPractice(PracticeOutcome("pass", "passed", "已核对", checked = true)))
            assertTrue(store.memories().single { it.cardId == cardId }.evidence.lastCheckPassed)
            assertEquals("Good", item().getString("grade"))
            store.handle(jo("type" to "dropCard", "id" to cardId))
            assertTrue(item().getBoolean("missing"))
            assertFalse(store.handle(jo("type" to "deckDetail", "id" to cardId)).getBoolean("ok"))
        }
    }

    @Test fun coachRetriesUseFreshAttemptsAndCommitOnlyToTheSelectedCardAndPosition() = isolated { name ->
        CoachPracticeShelf.clear()
        try {
            LearningStore(ctx, name).use { store ->
                store.collect("同知识点甲", "解甲")
                val other = store.memories().single().cardId
                store.collect("同知识点乙", "解乙")
                val cardId = store.memories().first { it.cardId != other }.cardId
                val point = WeakPoint("通分", listOf(cardId), "待核对", problemTypes = listOf("分式"), mistakes = listOf("漏项"))
                val target = DeckTarget(cardId, "数学", "分式", point)
                val request = jo("confirmed" to true, "topic" to "通分", "cardIds" to JSONArray(listOf(cardId)),
                    "problemTypes" to JSONArray(point.problemTypes), "mistakes" to JSONArray(point.mistakes))
                assertTrue(coachLabelsMatch(request, target))
                assertFalse(coachLabelsMatch(request.put("cardIds", JSONArray(listOf(other))), target))
                assertFalse(coachLabelsMatch(request.put("cardIds", JSONArray(listOf(cardId, other))), target))
                request.put("cardIds", JSONArray(listOf(cardId)))
                assertFalse(coachLabelsMatch(request.put("mistakes", JSONArray(listOf("其他错因"))), target))
                val items = listOf(PracticeItem("第一道变式", "提示一", "解一"), PracticeItem("第二道变式", "提示二", "解二"))
                val mixed = target.copy(point = point.copy(evidenceCardIds = listOf(other, cardId)))
                assertTrue(runCatching { store.saveCoachPractice(mixed, items) }.isFailure)
                val shelf = store.saveCoachPractice(target, items).items()
                assertEquals(2, shelf.size)
                assertEquals(listOf(0, 1), shelf.map { it.getInt("index") })
                assertTrue(shelf.all { it.getString("cardId") == cardId })
                val shortcut = shelf.single { it.getInt("index") == 1 }
                val id = shortcut.getString("id")
                val paper = shortcut.getString("paperId")
                fun rows() = store.call("deckGetPaper", "id" to paper).getJSONObject("paper").getJSONArray("items").items()
                assertTrue(rows().all { it.getString("cardId") == cardId })
                assertNull(store.commitPractice(PracticeOutcome(id, "passed", "列表 ID 不能计分")))
                val self = store.shelfPractice(id)
                assertEquals(items[1], self.item)
                assertNotEquals(id, self.id)
                val one = requireNotNull(store.commitPractice(PracticeOutcome(self.id, "passed", "个人自评")))
                assertFalse(one.getBoolean("checked"))
                assertEquals(id, one.getString("id"))
                assertEquals("self", rows()[1].getString("kind"))
                val superseded = store.shelfPractice(id)
                val checked = store.shelfPractice(id)
                assertEquals(3, setOf(self.id, superseded.id, checked.id).size)
                assertNull(store.commitPractice(PracticeOutcome(superseded.id, "passed", "过期", checked = true)))
                val valid = PracticeOutcome(checked.id, "needs_review", "第二次核对", checked = true)
                // A failure after the schedule update must roll back the attempt, too.
                store.writableDatabase.execSQL("""CREATE TEMP TRIGGER fail_review BEFORE INSERT ON card_events
                    WHEN NEW.kind='checked' BEGIN SELECT RAISE(ABORT,'fixture'); END""")
                try {
                    assertTrue(runCatching { store.commitPractice(valid) }.isFailure)
                    assertEquals("self", rows()[1].getString("kind"))
                    assertEquals("个人自评", CoachPracticeShelf.get(id)?.summary)
                    assertEquals(1, store.memories().single { it.cardId == cardId }.progress?.reps)
                } finally { store.writableDatabase.execSQL("DROP TRIGGER fail_review") }
                val two = requireNotNull(store.commitPractice(valid))
                assertNull(store.commitPractice(valid))
                assertNull(store.commitPractice(PracticeOutcome(self.id, "passed", "重放")))
                assertEquals(id, two.getString("id"))
                assertEquals(paper, two.getString("paperId"))
                assertEquals(cardId, two.getString("cardId"))
                assertEquals(1, two.getInt("index"))
                assertTrue(two.getBoolean("checked"))
                assertNotEquals(one.getString("reviewId"), two.getString("reviewId"))
                val saved = rows()
                assertEquals("", saved[0].getString("grade"))
                assertEquals("Again", saved[1].getString("grade"))
                assertEquals("checked", saved[1].getString("kind"))
                assertEquals(two.getString("reviewId"), saved[1].getString("reviewId"))
                assertEquals(2, store.coachPractices().length())
                assertEquals("第二次核对", store.coachPractices().items().single { it.getString("id") == id }.getString("noteSummary"))
                val all = store.memories()
                assertNull(all.single { it.cardId == other }.progress)
                val evidence = all.single { it.cardId == cardId }.evidence
                assertEquals(1, evidence.selfCount)
                assertEquals(1, evidence.checkedCount)
                assertEquals(1, evidence.wrongCount)
                val pending = store.shelfPractice(id)
                store.handle(jo("type" to "dropCard", "id" to cardId))
                assertNull(store.commitPractice(PracticeOutcome(pending.id, "passed", "卡片已删除")))
                assertTrue(runCatching { store.shelfPractice(id) }.isFailure)
                assertEquals(0, store.coachPractices().length())
            }
        } finally { CoachPracticeShelf.clear() }
    }

    @Test fun staleSelfRatingsCannotOverwriteHandwritingOrAdvanceSpacingTwice() = isolated { name ->
        CoachPracticeShelf.clear()
        try {
            LearningStore(ctx, name).use { store ->
                store.collect("原题", "解析")
                val cardId = store.memories().single().cardId
                val items = JSONArray().put(jo("cardId" to cardId, "question" to "变式", "explanation" to "解析"))
                val draft = jo("mode" to "ai", "items" to items)
                fun save() = store.call("deckSavePaper", "paper" to draft).getJSONObject("paper").getString("id")
                val paper = save()
                val otherPaper = save()
                fun self(reviewId: String = "") = store.handle(jo("type" to "deckLog", "kind" to "self",
                    "id" to cardId, "paperId" to paper, "index" to 0, "grade" to "Good", "reviewId" to reviewId))
                fun reject(response: JSONObject) {
                    assertFalse(response.getBoolean("ok"))
                    assertTrue(response.getBoolean("stale"))
                }
                val first = self().getString("reviewId")
                reject(self())
                val otherAttempt = store.paperPractice(otherPaper, 0)
                val retry = store.paperPractice(paper, 0)
                val result = requireNotNull(store.commitPractice(PracticeOutcome(retry.id, "passed", "通过", checked = true)))
                val latest = result.getString("reviewId")
                reject(self(first))
                reject(self())
                assertEquals(2, store.memories().single().progress?.reps)
                val row = store.call("deckGetPaper", "id" to paper).getJSONObject("paper").getJSONArray("items").getJSONObject(0)
                assertEquals("checked", row.getString("kind"))
                assertEquals(latest, row.getString("reviewId"))
                val abandoned = store.paperPractice(paper, 0)
                store.call("deckLog", "id" to cardId, "kind" to "help", "paperId" to paper, "index" to 0)
                assertTrue(self(latest).getBoolean("ok"))
                reject(self(latest))
                assertNull(store.commitPractice(PracticeOutcome(abandoned.id, "needs_review", "迟到", checked = true)))
                assertNotNull(store.commitPractice(PracticeOutcome(otherAttempt.id, "passed", "其他试卷", checked = true)))
                val memory = store.memories().single()
                assertEquals(4, memory.progress?.reps)
                assertEquals(2, memory.evidence.selfCount)
                assertEquals(2, memory.evidence.checkedCount)
                assertEquals(0, memory.evidence.wrongCount)
            }
        } finally { CoachPracticeShelf.clear() }
    }
    @Test fun largeTopicSnapshotUsesCalendarWindowsAndUniqueCards() = isolated { name ->
        LearningStore(ctx, name).use { store ->
            val db = store.writableDatabase
            db.deckTransaction {
                repeat(2000) { store.collect("合成练习 $it", "解") }
            }
            val deck = DeckStore(db)
            val id = store.memories(1,0).single().cardId
            val day = java.time.LocalDate.now()
            fun event(days: Long, kind: String, result: String) {
                val at=day.minusDays(days).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                db.execSQL("""INSERT INTO card_events(card_id,at,kind,grade,result,summary,mistake,paper_id,item_index)
                    VALUES(?,?,?,'',?,'','','',-1)""", arrayOf<Any>(id,at,kind,result))
            }
            event(14,"checked","correct")
            event(7,"checked","wrong")
            event(6,"checked","wrong")
            event(6,"checked","correct")
            event(1,"uncertain","")
            event(0,"self","wrong")
            val start=android.os.SystemClock.elapsedRealtime()
            val snapshot=deck.coachSnapshot()
            val read=android.os.SystemClock.elapsedRealtime()
            val evidence=snapshot.single { it.first.cardId==id }.first.evidence
            assertEquals(true,evidence.recentPass)
            assertEquals(false,evidence.previousPass)
            assertEquals(4,evidence.checkedCount) // lifetime includes the check from 14 days ago
            val points=kotlinx.coroutines.runBlocking {
                LocalStudyCoach(CoachTransport { _,_,_->error("offline") }).analyze(snapshot.map { it.first })
            }
            assertEquals(2,points.size)
            assertTrue(points.all { it.evidenceCardIds.distinct().size==2000 })
            val done=android.os.SystemClock.elapsedRealtime()
            java.io.File(ctx.getExternalFilesDir("coach-repro"),"bench.txt")
                .writeText("cards=2000 topics=2 readMs="+(read-start)+" analysisMs="+(done-read))
        }
    }
}
