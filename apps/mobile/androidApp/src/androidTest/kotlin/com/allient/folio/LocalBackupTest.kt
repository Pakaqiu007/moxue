package com.allient.folio

import org.junit.Assert.assertNull
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.allient.folio.home.LibrarySettings
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.TimeZone
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Smart local backups: retention, verification, change detection and what an archive contains. */
@RunWith(AndroidJUnit4::class)
class LocalBackupTest {
    private lateinit var sandbox: File
    private lateinit var context: Context
    private lateinit var folder: File
    private val utc = TimeZone.getTimeZone("UTC")

    @Before
    fun setUp() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val id = UUID.randomUUID().toString()
        sandbox = File(target.cacheDir, "backup-tests-$id").apply { mkdirs() }
        folder = File(sandbox, "Folio Backups").apply { mkdirs() }
        context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = File(sandbox, "files").apply { mkdirs() }
            override fun getCacheDir(): File = File(sandbox, "cache").apply { mkdirs() }
            override fun getDatabasePath(name: String): File = File(sandbox, "db/$name").apply { parentFile!!.mkdirs() }
            // Keeps the app's real backup settings untouched.
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = target.getSharedPreferences("test-$id-$name", mode)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: android.database.sqlite.SQLiteDatabase.CursorFactory?): android.database.sqlite.SQLiteDatabase =
                android.database.sqlite.SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, android.database.sqlite.SQLiteDatabase.CREATE_IF_NECESSARY)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: android.database.sqlite.SQLiteDatabase.CursorFactory?, handler: android.database.DatabaseErrorHandler?): android.database.sqlite.SQLiteDatabase =
                android.database.sqlite.SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, android.database.sqlite.SQLiteDatabase.CREATE_IF_NECESSARY, handler)
        }
        PDFBoxResourceLoader.init(context)
    }

    @After
    fun tearDown() {
        LocalBackupStore(context).preferences.edit().clear().commit()
        sandbox.deleteRecursively()
    }

    private fun utc(text: String): Long = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).apply { timeZone = utc }.parse(text)!!.time
    private fun version(text: String) = BackupVersion(text, "Folio-Backup-$text.knotes", utc(text), 1000)

    @Test
    fun aSmallLimitKeepsTheNewestAndTheLatestOfEarlierDays() {
        val utc = TimeZone.getTimeZone("UTC")
        val hour = 60L * 60 * 1000
        val day = 24 * hour
        val now = 100 * day + 12 * hour
        fun at(id: String, time: Long) = BackupVersion(id, id, time, 1)
        val all = listOf(at("now", now), at("earlier-today", now - hour), at("yesterday", now - day), at("yesterday-early", now - day - hour),
            at("last-week", now - 6 * day), at("older", now - 40 * day))
        assertEquals(setOf("now", "yesterday", "last-week"), BackupRetention.keep(all.shuffled(), now, utc, limit = 3))
        // With too few days to fill the limit, the next most recent ones are kept.
        val today = (0..5).map { at("t$it", now - it * hour) }
        assertEquals(setOf("t0", "t1", "t2"), BackupRetention.keep(today, now, utc, limit = 3))
    }

    @Test
    fun aNewUserKeepsThreeBackupsAndAnExistingOneKeepsWhatTheyHad() {
        val preferences = "keep-" + UUID.randomUUID()
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val fresh = LocalBackupStore(target, preferences)
        try {
            assertEquals(3, fresh.read().keep)
            fresh.configure(Uri.parse("content://test/tree/a"), "A", true)
            assertEquals(3, fresh.read().keep)
            // As saved by a version without the setting: a folder and no number.
            fresh.preferences.edit().remove("keep").commit()
            assertEquals(BackupRetention.MAX_KEPT, fresh.read().keep)
            fresh.configure(Uri.parse("content://test/tree/b"), "B", true)
            assertEquals(BackupRetention.MAX_KEPT, fresh.read().keep)
            fresh.setKeep(10)
            assertEquals(10, fresh.read().keep)
            // After a reinstall the preferences are gone but the folder still holds the history: none of it may be pruned.
            for (existing in listOf(22, null)) {
                fresh.preferences.edit().clear().commit()
                fresh.configure(Uri.parse("content://test/tree/old"), "Old", true, existing)
                assertEquals(BackupRetention.MAX_KEPT, fresh.read().keep)
            }
            // A number the user picked stays, whatever the next folder holds.
            fresh.setKeep(3)
            fresh.configure(Uri.parse("content://test/tree/other"), "Other", true, 22)
            assertEquals(3, fresh.read().keep)
        } finally {
            target.deleteSharedPreferences(preferences)
        }
    }

    @Test
    fun retentionKeepsRecentDailyWeeklyAndMonthlyVersions() {
        val now = utc("2026-10-19 12:00") // a Monday
        val all = listOf(
            "2026-10-19 10:00", "2026-10-19 09:00", "2026-10-19 08:00", "2026-10-19 07:00", "2026-10-19 06:00", "2026-10-19 05:00",
            "2026-10-18 23:00", "2026-10-18 12:00", // yesterday: newest of the day only
            "2026-10-13 15:00", // six days ago, still a daily slot
            "2026-10-12 20:00", "2026-10-12 10:00", // same week as Oct 18, which is newer
            "2026-10-01 09:00", // week of Sep 28
            "2026-09-20 08:00", "2026-09-10 08:00", // September: newest only
            "2026-05-03 08:00", // sixth month back
            "2026-04-30 08:00", "2025-10-01 08:00", // outside every window
        ).map(::version)
        val kept = BackupRetention.keep(all.shuffled(), now, utc)
        assertEquals(setOf("2026-10-19 10:00", "2026-10-19 09:00", "2026-10-19 08:00", "2026-10-19 07:00", "2026-10-19 06:00",
            "2026-10-18 23:00", "2026-10-13 15:00", "2026-10-01 09:00", "2026-09-20 08:00", "2026-05-03 08:00"), kept)
    }

    @Test
    fun retentionAloneBoundsTheNumberOfBackups() {
        // A backup every 30 minutes for a year, pruned after each one as the app does.
        var folderContents = listOf<BackupVersion>()
        var time = utc("2025-10-19 00:00")
        val end = utc("2026-10-19 00:00")
        var peak = 0
        while (time < end) {
            val newest = BackupVersion("v$time", "Folio-Backup-$time.knotes", time, 1)
            val keep = BackupRetention.keep(folderContents + newest, time, utc, setOf(newest.id))
            folderContents = (folderContents + newest).filter { it.id in keep }
            assertTrue(newest in folderContents)
            peak = maxOf(peak, folderContents.size)
            time += 30L * 60 * 1000
        }
        assertTrue("kept $peak", peak <= BackupRetention.MAX_KEPT)
        assertTrue(folderContents.size >= BackupRetention.RECENT + BackupRetention.DAYS)
        // An old, lone backup is still the newest one and is never removed.
        val lone = version("2019-01-01 00:00")
        assertEquals(setOf(lone.id), BackupRetention.keep(listOf(lone), end, utc))
    }

    @Test
    fun pruningRemovesOnlyOwnBackupsAndNeverTheNewest() {
        configure()
        saveLibrary(listOf(Notebook(title = "Kept")))
        val foreign = listOf("notes.pdf", "Folio-Backup-final.knotes", "Folio-Full-Library-20240101-000000.knotes", "My-Folio-Backup-20240101-000000-000.knotes", "Other.partial")
            .map { File(folder, it).apply { writeText("not ours") } }
        val format = java.text.SimpleDateFormat("yyyyMMdd-HHmmss-SSS", java.util.Locale.US)
        val old = (1..30).map { day ->
            val prefix = if (day % 2 == 0) "Knotes" else "Folio"
            File(folder, "$prefix-Backup-${format.format(java.util.Date(System.currentTimeMillis() - (400L + day) * 24 * 60 * 60 * 1000))}.knotes").apply { writeText("old") }
        }
        val stalePartial = File(folder, "Folio-Backup-${format.format(java.util.Date(System.currentTimeMillis() - 3L * 24 * 60 * 60 * 1000))}.knotes.partial").apply { writeText("partial") }
        LocalBackupStore(context).setKeep(BackupRetention.MAX_KEPT)
        val outcome = runner().run(force = false) as LocalBackupRunner.Outcome.Saved
        assertTrue(File(outcome.version.id).isFile)
        foreign.forEach { assertTrue("${it.name} must be untouched", it.isFile && it.readText() == "not ours") }
        assertFalse(stalePartial.exists())
        val remaining = folder.listFiles()!!.filter { BackupNames.isOwned(it.name) }
        // All old backups are over a year old: only the 4 most recent of them survive, with the new one.
        assertEquals(BackupRetention.RECENT, remaining.size)
        assertTrue(remaining.any { it.name == outcome.version.name })
        assertEquals(old.size - (BackupRetention.RECENT - 1), outcome.deleted.count { !it.endsWith(".partial") })
    }

    @Test
    fun verificationRejectsTruncatedOrInconsistentArchives() {
        val note = Notebook(title = "Verified", attachments = listOf(attachment("verified.txt")))
        val archive = NotebookFiles(context).exportLibraryBackup(listOf(note), com.allient.folio.home.LibrarySettings())
        val bytes = archive.readBytes()
        assertEquals(bytes.size.toLong(), BackupArchiveVerifier.verify(bytes.inputStream(), 1))
        listOf(bytes.size / 2, bytes.size - 10, bytes.size - 1).forEach { length ->
            try { BackupArchiveVerifier.verify(bytes.copyOf(length).inputStream(), 1); fail("Accepted an archive truncated to $length bytes") }
            catch (expected: IOException) {}
        }
        try { BackupArchiveVerifier.verify(bytes.inputStream(), 2); fail("Accepted a wrong notebook count") } catch (expected: IOException) {}
        // A truncated source never becomes a backup and leaves no temporary file behind.
        val truncated = File(sandbox, "truncated.knotes").apply { writeBytes(bytes.copyOf(bytes.size - 10)) }
        try { DirectoryBackupFolder(folder).write(truncated, BackupNames.create(System.currentTimeMillis()), 1) {}; fail("Wrote a truncated backup") }
        catch (expected: IOException) {}
        assertTrue(folder.listFiles()!!.isEmpty())
        DirectoryBackupFolder(folder).write(archive, BackupNames.create(System.currentTimeMillis()), 1) {}
        assertEquals(1, folder.listFiles()!!.size)
    }

    @Test
    fun noBackupIsWrittenWhenNothingChanged() {
        configure()
        val note = Notebook(title = "Unchanged")
        saveLibrary(listOf(note))
        LocalBackupStore(context).markChanged()
        Thread.sleep(5) // the change happens strictly before the backup snapshot
        assertTrue(runner().run(force = false) is LocalBackupRunner.Outcome.Saved)
        assertFalse(LocalBackupStore(context).read().hasUnbackedChanges)
        assertTrue(runner().run(force = false) is LocalBackupRunner.Outcome.Unchanged)
        assertEquals(1, ownedBackups().size)
        saveLibrary(listOf(note.copy(title = "Changed")))
        Thread.sleep(5) // distinct file names
        assertTrue(runner().run(force = false) is LocalBackupRunner.Outcome.Saved)
        assertEquals(2, ownedBackups().size)
    }

    @Test
    fun lowFreeSpaceSkipsTheBackupAndReportsIt() {
        configure()
        saveLibrary(listOf(Notebook(title = "No space")))
        val outcome = LocalBackupRunner(context, LocalBackupStore(context), { DirectoryBackupFolder(folder) }, localFreeBytes = { 50L * 1024 * 1024 }).run(force = true)
        assertTrue(outcome is LocalBackupRunner.Outcome.LowSpace)
        assertTrue((outcome as LocalBackupRunner.Outcome.LowSpace).needed >= LocalBackupRunner.MIN_FREE_BYTES)
        assertTrue(folder.listFiles()!!.isEmpty())
        assertTrue(LocalBackupStore(context).read().error!!.contains("free space"))
    }

    @Test
    fun libraryBackupExcludesPdfAndEpubOriginalsAndCovers() = runBlocking {
        val pdf = File(sandbox, "book.pdf").also { file ->
            PDDocument().use { doc ->
                val page = PDPage(); doc.addPage(page)
                PDPageContentStream(doc, page).use { it.beginText(); it.setFont(PDType1Font.HELVETICA, 20f); it.newLineAtOffset(40f, 700f); it.showText("Original book text"); it.endText() }
                doc.save(file)
            }
        }
        val epub = File(sandbox, "book.epub").also(::writeEpub)
        val media = attachment("kept-attachment.txt")
        ReaderStore(context).use { store ->
            listOf(pdf, epub).forEach { store.importDocument(Uri.fromFile(it)) }
            assertEquals(2, store.documents().size)
        }
        val readerFiles = File(context.filesDir, "media/reader").listFiles()!!.filter { it.isFile }
        assertTrue("originals and covers are in app storage", readerFiles.size >= 2)
        val archive = NotebookFiles(context).exportLibraryBackup(listOf(Notebook(title = "With media", attachments = listOf(media))), com.allient.folio.home.LibrarySettings())
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(archive.inputStream()).use { zip -> while (true) { val entry = zip.nextEntry ?: break; entries[entry.name] = zip.readBytes() } }
        val originals = (readerFiles + pdf + epub).map { it.readBytes() }
        entries.forEach { (name, data) ->
            assertTrue("unexpected entry $name", name == "manifest.json" || name == "library.json.zst" || name.startsWith("notebooks/") || name.startsWith("assets/"))
            originals.forEach { original -> assertFalse("$name is a copy of a reader file", data.contentEquals(original)) }
        }
        // Notebook media stay in the backup.
        assertEquals(1, entries.keys.count { it.startsWith("assets/") })
        assertArrayEquals(File(media.path).readBytes(), entries.entries.single { it.key.startsWith("assets/") }.value)
        val library = JSONObject(String(com.github.luben.zstd.ZstdInputStream(entries.getValue("library.json.zst").inputStream()).use { it.readBytes() }))
        val docs = library.getJSONObject("reader").getJSONArray("documents")
        assertEquals(2, docs.length())
        for (i in 0 until docs.length()) {
            assertEquals("", docs.getJSONObject(i).getString("path"))
            assertEquals("", docs.getJSONObject(i).getJSONObject("cover").getString("path"))
        }
    }

    @Test
    fun deckChangesTriggerBackupAndRestoreAsSeparateLinkedCopies() {
        configure()
        val note = Notebook(title = "原卷", pages = listOf(NotebookPage()))
        saveLibrary(listOf(note))
        val photo = "data:image/jpeg;base64,AA=="
        val original = LearningStore(context).use { store ->
            val card = jo("question" to "解方程", "answer" to "旧解", "subject" to "数学", "tags" to "移项",
                "images" to org.json.JSONArray().put(jo("src" to photo, "back" to false)),
                "origin" to jo("noteId" to note.id, "pageId" to note.pages.single().id))
            store.handle(jo("type" to "collect", "card" to card))
            store.handle(jo("type" to "collect", "card" to card.put("answer", "新解")))
            val id = store.memories().single().cardId
            val paper = jo("mode" to "local", "items" to org.json.JSONArray().put(jo("cardId" to id)))
            val saved = store.handle(jo("type" to "deckSavePaper", "paper" to paper)).getJSONObject("paper")
            store.handle(jo("type" to "deckLog", "id" to id, "kind" to "self", "grade" to "Good",
                "paperId" to saved.getString("id"), "index" to 0))
            store.writableDatabase.execSQL("INSERT INTO docs(id,name,pages) VALUES('course','course-not-in-deck',1)")
            id
        }
        assertTrue(runner().run(force = false) is LocalBackupRunner.Outcome.Saved)
        assertTrue(runner().run(force = false) is LocalBackupRunner.Outcome.Unchanged)
        LearningStore(context).use { store ->
            val edited = store.handle(jo("type" to "deckEdit", "id" to original, "section" to "方程"))
            assertTrue(edited.getBoolean("ok"))
        }
        assertTrue(runner().run(force = false) is LocalBackupRunner.Outcome.Saved)
        val archive = File(folder, requireNotNull(LocalBackupStore(context).read().lastFile))
        val files = NotebookFiles(context)
        files.verifyLibraryBackup(archive, listOf(note))
        val imported = files.importLibraryBackup(Uri.fromFile(archive)).notebooks.single()
        assertNotEquals(note.id, imported.id)
        LearningStore(context).use { store ->
            val memories = store.memories()
            assertEquals(2, memories.size)
            val copy = memories.single { it.cardId != original }
            assertEquals("方程", copy.section)
            assertEquals(1, copy.progress?.reps)
            assertEquals(2, copy.evidence.archives)
            assertEquals(1, copy.evidence.selfCount)
            val details = store.handle(jo("type" to "deckDetail", "id" to copy.cardId))
            val card = details.getJSONObject("card")
            assertEquals("新解", card.getString("answer"))
            assertEquals(imported.id, card.getJSONObject("origin").getString("noteId"))
            assertEquals(imported.pages.single().id, card.getJSONObject("origin").getString("pageId"))
            val first = details.getJSONArray("events").items().last()
            val old = store.handle(jo("type" to "deckDetail", "id" to copy.cardId, "eventId" to first.getString("id")))
                .getJSONObject("snapshot")
            assertEquals("旧解", old.getString("answer"))
            assertEquals(photo, old.getJSONArray("images").getJSONObject(0).getString("src"))
            val papers = store.handle(jo("type" to "deckIndex")).getJSONArray("papers").items()
            assertEquals(2, papers.size)
            val paper = store.handle(jo("type" to "deckGetPaper", "id" to papers.first().getString("id"))).getJSONObject("paper")
            assertEquals(1, paper.getInt("done"))
            assertEquals(copy.cardId, paper.getJSONArray("items").getJSONObject(0).getString("cardId"))
            assertEquals(1, store.sources().getJSONArray("docs").length())
        }
    }

    @Test
    fun repeatRestoreKeepsIndependentProgressAndOnlyRecoversDeletedCopies() {
        val files = NotebookFiles(context)
        val original = LearningStore(context).use { store ->
            val card = jo("question" to "解一元方程", "answer" to "先移项")
            repeat(2) { store.handle(jo("type" to "collect", "card" to card)) }
            val id = store.memories().single().cardId
            val draft = jo("mode" to "local", "items" to JSONArray().put(jo("cardId" to id)))
            val saved = store.handle(jo("type" to "deckSavePaper", "paper" to draft)).getJSONObject("paper")
            id to saved.getString("id")
        }
        val archive = files.exportLibraryBackup(emptyList(), LibrarySettings())
        val uri = Uri.fromFile(archive)
        files.importLibraryBackup(uri)
        val copy = LearningStore(context).use { store ->
            val id = store.memories().single { it.cardId != original.first }.cardId
            val paper = store.handle(jo("type" to "deckIndex")).getJSONArray("papers").items()
                .single { it.getString("id") != original.second }.getString("id")
            assertTrue(store.handle(jo("type" to "deckEdit", "id" to id, "section" to "本机补记")).getBoolean("ok"))
            assertTrue(store.handle(jo("type" to "deckLog", "id" to id, "kind" to "self",
                "grade" to "Good", "paperId" to paper, "index" to 0)).getBoolean("ok"))
            id to paper
        }
        fun LearningStore.item() = handle(jo("type" to "deckGetPaper", "id" to copy.second))
            .getJSONObject("paper").getJSONArray("items").getJSONObject(0)
        files.importLibraryBackup(uri)
        LearningStore(context).use { store ->
            val all = store.memories()
            assertEquals(2, all.size)
            assertNull(all.single { it.cardId == original.first }.progress)
            val imported = all.single { it.cardId == copy.first }
            assertEquals("本机补记", imported.section)
            assertEquals(2, imported.evidence.archives)
            assertEquals(1, imported.evidence.selfCount)
            assertEquals(1, imported.progress?.reps)
            assertEquals(2, store.handle(jo("type" to "deckIndex")).getJSONArray("papers").length())
            assertEquals(copy.first, store.item().getString("cardId"))
            assertEquals("Good", store.item().getString("grade"))
            store.handle(jo("type" to "dropCard", "id" to copy.first))
            assertTrue(store.item().getBoolean("missing"))
        }
        files.importLibraryBackup(uri)
        LearningStore(context).use { store ->
            val recovered = store.memories().single { it.cardId != original.first }
            assertNotEquals(copy.first, recovered.cardId)
            assertEquals(2, recovered.evidence.archives)
            assertEquals(2, store.handle(jo("type" to "deckIndex")).getJSONArray("papers").length())
            assertEquals(recovered.cardId, store.item().getString("cardId"))
            assertEquals("Good", store.item().getString("grade"))
        }
    }

    @Test
    fun legacyLibraryWithoutDeckLeavesV2IntactAndNextBackupPreservesHistoryAndFts() {
        val files = NotebookFiles(context)
        val note = Notebook(title = "旧笔记")
        val legacy = files.exportLibraryBackup(listOf(note), LibrarySettings())
        java.util.zip.ZipFile(legacy).use { zip ->
            assertNull(zip.getEntry(DeckBackup.PATH))
            val manifest = zip.getInputStream(zip.getEntry("manifest.json")).bufferedReader().use { it.readText() }
            assertFalse(JSONObject(manifest).has(DeckBackup.HASH))
        }
        val progress = SpacedRepetition.Review(100, 3, 2000, 3, 1)
        context.openOrCreateDatabase("learning.db", 0, null).use { db ->
            db.execSQL("CREATE TABLE cards(id TEXT PRIMARY KEY,title TEXT,tags TEXT,payload TEXT,schedule TEXT)")
            db.execSQL("CREATE TABLE docs(id TEXT PRIMARY KEY,name TEXT,pages INTEGER,kind TEXT,ref_id TEXT,updated_at INTEGER)")
            db.execSQL("CREATE VIRTUAL TABLE passages USING fts4(doc,location,body,terms,notindexed=doc,notindexed=location,notindexed=body)")
            db.execSQL("CREATE TABLE passage_meta(doc TEXT,location TEXT,page_id TEXT,page_index INTEGER,outline TEXT,PRIMARY KEY(doc,location))")
            db.execSQL("CREATE TABLE spaces(id TEXT PRIMARY KEY,name TEXT,doc_ids TEXT)")
            db.execSQL("INSERT INTO docs VALUES('d','旧资料',1,'note','book',0)")
            db.execSQL("INSERT INTO passages VALUES('d','正文','求原函数','积分')")
            db.execSQL("INSERT INTO passage_meta VALUES('d','正文','p',0,'章节')")
            db.execSQL("INSERT INTO cards VALUES('prior','旧题','积分',?,?)", arrayOf(
                jo("question" to "旧题", "stage" to "阶段一", "tags" to "积分").toString(),
                SpacedRepetition.encode(progress)))
            db.version = 2
        }
        assertEquals("旧笔记", files.importLibraryBackup(Uri.fromFile(legacy)).notebooks.single().title)
        context.openOrCreateDatabase("learning.db", 0, null).use { db -> assertEquals(2, db.version) }
        val upgraded = files.exportLibraryBackup(emptyList(), LibrarySettings())
        files.verifyLibraryBackup(upgraded, emptyList())
        files.importLibraryBackup(Uri.fromFile(upgraded))
        LearningStore(context).use { store ->
            assertEquals(3, store.readableDatabase.version)
            assertEquals("p", store.search(listOf("d"), "积分", false).getJSONObject(0).getString("pageId"))
            val memories = store.memories()
            assertEquals(2, memories.size)
            assertTrue(memories.any { it.cardId == "prior" })
            for (memory in memories) {
                assertEquals(progress, memory.progress)
                val detail = store.handle(jo("type" to "deckDetail", "id" to memory.cardId))
                assertEquals("阶段一", detail.getJSONObject("card").getString("stage"))
                assertEquals("legacy", detail.getJSONArray("events").items().single().getString("kind"))
            }
        }
    }

    @Test
    fun mismatchedDeckEntriesAndCorruptChecksumsFailVerificationAndRestore() {
        val files = NotebookFiles(context)
        val original = LearningStore(context).use { store ->
            store.handle(jo("type" to "collect", "card" to jo("question" to "校验用题")))
            store.memories().single()
        }
        val archive = files.exportLibraryBackup(emptyList(), LibrarySettings())
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(archive.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes()
            }
        }
        val packed = entries.getValue(DeckBackup.PATH)
        val base = entries.getValue("manifest.json")
        fun manifest(change: JSONObject.() -> Unit) = JSONObject(String(base, Charsets.UTF_8)).apply(change).toString().toByteArray()
        val cases = listOf(
            entries - DeckBackup.PATH,
            entries + ("manifest.json" to manifest { remove(DeckBackup.HASH) }),
            entries + ("manifest.json" to manifest { put(DeckBackup.HASH, "0".repeat(64)) }),
            entries + (DeckBackup.PATH to packed.copyOf(packed.size / 2)),
            entries + ("deck.bin.zst.extra" to packed),
            entries + ("DECK.bin.zst" to packed),
        )
        for ((i, values) in cases.withIndex()) {
            val file = File(sandbox, "bad-deck-$i.folio")
            ZipOutputStream(file.outputStream()).use { zip ->
                for ((name, data) in values) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(data)
                    zip.closeEntry()
                }
            }
            try { files.verifyLibraryBackup(file, emptyList()); fail("Verified invalid deck $i") }
            catch (expected: IOException) { assertEquals(R.string.error_backup_verify, expected.findUserMessage()?.messageRes) }
            try { files.importLibraryBackup(Uri.fromFile(file)); fail("Imported invalid deck $i") }
            catch (_: Exception) { }
            LearningStore(context).use { assertEquals(original, it.memories().single()) }
        }
        // A rolled-back attempt must not suppress a valid retry.
        files.importLibraryBackup(Uri.fromFile(archive))
        LearningStore(context).use { assertEquals(2, it.memories().size) }
    }

    @Test
    fun deckHistoryMustPointAtItsOwnPaperItemEvenWithAValidChecksum() {
        val card = jo("type" to "card", "id" to "a", "card" to jo("question" to "题一"), "edits" to jo())
        val paper = jo("type" to "paper", "id" to "p", "mode" to "local", "createdAt" to 0L,
            "items" to JSONArray().put(jo("cardId" to "a")).put(jo("cardId" to "", "missing" to true)))
        val collected = jo("type" to "event", "id" to "a", "kind" to "collect", "at" to 0L,
            "grade" to "", "result" to "", "paperId" to "", "index" to -1)
        val reviewed = jo("type" to "event", "id" to "a", "kind" to "self", "at" to 1L,
            "grade" to "Good", "result" to "", "paperId" to "p", "index" to 0)
        fun verify(vararg rows: JSONObject) {
            val buffer = java.io.ByteArrayOutputStream()
            java.io.DataOutputStream(buffer).use { output ->
                output.writeInt(1)
                for (row in rows) {
                    val bytes = row.toString().toByteArray()
                    output.writeInt(bytes.size)
                    output.write(bytes)
                }
                output.writeInt(0)
            }
            val bytes = buffer.toByteArray()
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            DeckBackup.verify(bytes.inputStream(), digest)
        }
        verify(card, paper, collected, reviewed)
        assertTrue(runCatching { verify(card, card, paper, collected) }.isFailure)
        assertTrue(runCatching { verify(card, paper, reviewed) }.isFailure)
        assertTrue(runCatching { verify(card, paper, collected, reviewed.put("index", 1)) }.isFailure)
        assertTrue(runCatching { verify(card, paper, collected, reviewed.put("index", 2)) }.isFailure)
    }

    @Test
    fun damagedDeckOrReaderFailureRollsBackEveryImportedCard() {
        LearningStore(context).use { store ->
            store.handle(jo("type" to "collect", "card" to jo("question" to "独立测试题")))
        }
        DeckBackup.capture(context) {}.use { snapshot ->
            val file = requireNotNull(snapshot.file)
            for (damaged in listOf(true, false)) {
                var readerCalled = false
                val result = runCatching {
                    com.github.luben.zstd.ZstdInputStream(file.inputStream()).use { input ->
                        DeckBackup.restore(context, input, if (damaged) "bad" else snapshot.digest, emptyMap()) {
                            readerCalled = true
                            throw IOException("reader failure")
                        }
                    }
                }
                assertTrue(result.isFailure)
                assertEquals(!damaged, readerCalled)
                LearningStore(context).use { store -> assertEquals(1, store.memories().size) }
            }
        }
    }

    private fun configure() = LocalBackupStore(context).configure(Uri.parse("content://test/tree/backups"), "Test folder", true)
    /** Deleting the newest backup must not leave Folio thinking the notes are still backed up. */
    @Test
    fun deletingTheNewestBackupMakesTheNextOneWriteAgain() {
        val store = LocalBackupStore(context)
        store.configure(Uri.parse("content://test/tree/delete"), "Delete", true)
        val files = DirectoryBackupFolder(folder)
        val first = (runner().run(force = false) as LocalBackupRunner.Outcome.Saved).version
        Thread.sleep(20)
        val second = (runner().run(force = true) as LocalBackupRunner.Outcome.Saved).version
        val signature = store.read().signature
        deleteBackup(files, store, first.id)
        assertEquals("an older one changes nothing", signature, store.read().signature)
        assertEquals(second.name, store.read().lastFile)
        Thread.sleep(20)
        val third = (runner().run(force = true) as LocalBackupRunner.Outcome.Saved).version
        deleteBackup(files, store, third.id)
        assertEquals(second.name, store.read().lastFile)
        assertEquals(second.createdAt, store.read().lastSuccess)
        assertTrue(store.read().hasUnbackedChanges)
        val again = runner().run(force = false)
        assertTrue("$again", again is LocalBackupRunner.Outcome.Saved)
        files.list().forEach { deleteBackup(files, store, it.id) }
        assertNull(store.read().lastFile)
        assertEquals(0L, store.read().lastSuccess)
        assertTrue(files.list().isEmpty())
    }

    private fun runner() = LocalBackupRunner(context, LocalBackupStore(context), { DirectoryBackupFolder(folder) })
    private fun ownedBackups() = folder.listFiles()!!.filter { BackupNames.isOwned(it.name) && !BackupNames.isPartial(it.name) }
    private fun saveLibrary(notes: List<Notebook>) {
        val storage = NotebookStorage(context)
        try { storage.save(notes, com.allient.folio.home.LibrarySettings()) } finally { storage.close() }
    }
    private fun attachment(name: String): NoteAttachment {
        val file = File(File(context.filesDir, "media").apply { mkdirs() }, "${UUID.randomUUID()}-$name").apply { writeText("Notebook media $name") }
        return NoteAttachment(name = name, path = file.absolutePath, mimeType = "text/plain")
    }
    private fun writeEpub(file: File) {
        val entries = linkedMapOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="EPUB/package.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
            "EPUB/package.opf" to """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" unique-identifier="id" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">urn:uuid:backup</dc:identifier><dc:title>Backup Sample</dc:title><dc:language>en</dc:language><meta property="dcterms:modified">2026-10-16T00:00:00Z</meta></metadata><manifest><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/><item id="nav" href="nav.xhtml" properties="nav" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="chapter"/></spine></package>""",
            "EPUB/chapter.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>One</title></head><body><p>Backup chapter.</p></body></html>""",
            "EPUB/nav.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>Contents</title></head><body><nav epub:type="toc"><ol><li><a href="chapter.xhtml">One</a></li></ol></nav></body></html>""",
        )
        ZipOutputStream(file.outputStream()).use { zip -> entries.forEach { (name, text) -> zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() } }
    }
}
