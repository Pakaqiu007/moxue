package com.allient.folio

import android.content.Context
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

internal fun resourceHint(e: Exception) = when(e) {
    is ResourceProblem -> e.hint
    is CourseImportError -> e.hint
    is java.util.zip.ZipException -> "压缩包无法读取，请检查是否损坏或加密"
    is java.io.IOException -> "文件未能读取，请检查网络、登录状态和本机空间后重试"
    else -> "请确认页面已加载，文件格式正确且未加密"
}

private data class ResourceTransfer(
    val site: String, val name: String, val id: String = UUID.randomUUID().toString()
) {
    fun packet(status: String, message: String, progress: Int = 100, receipt: ResourceReceipt? = null) = jo(
        "type" to "resourceDownloadState", "downloadId" to id, "siteId" to site, "filename" to name,
        "mime" to ResourceFiles.mime(name), "status" to status, "progress" to progress, "localPath" to "",
        "docId" to receipt?.docId.orEmpty(), "noteId" to receipt?.noteId.orEmpty(), "message" to message,
        "error" to if (status == "error") message else "", "zipEntries" to JSONArray()
    )
}

internal class ResourceTransfers(
    context: Context, private val scope: CoroutineScope, private val io: CoroutineDispatcher,
    private val library: LearningStore, private val repo: NotebookViewModel,
    private val send: (JSONObject) -> Unit, private val jump: (Notebook) -> Unit,
    private val showClass: () -> Unit, private val notice: (String) -> Unit
) {
    private val app = context.applicationContext
    private val engine = ResourceDownloadEngine()
    private val zip = ResourceZip()
    private val root = File(app.cacheDir, "resource-" + UUID.randomUUID())
    private val previews = linkedMapOf<String,Pair<ResourceTransfer, File>>()
    private var job by mutableStateOf<Job?>(null)
    val busy get() = job != null
    var status by mutableStateOf("")
        private set
    var recentSynced by mutableStateOf<Pair<String, Notebook>?>(null)
        private set
    private var lastNote: Notebook? = null
    private var active: ResourceTransfer? = null

    fun dismissRecentSynced() { recentSynced = null }
    fun openRecentSynced() {
        val book = recentSynced?.second ?: return
        recentSynced = null
        showClass()
        jump(book)
    }

    private fun start(work: suspend () -> Unit) {
        resourceCheck(!busy, "请等本批资料完成，或先取消下载")
        recentSynced = null
        val previous = previews.keys.toSet()
        val run = scope.launch(start = CoroutineStart.LAZY) {
            try {
                withContext(Dispatchers.IO) { root.mkdirs() }
                work()
            } catch (e: CancellationException) {
                active?.let { send(it.packet("error","已取消，已导入的资料会保留",0)) }
                throw e
            } catch (e: Exception) {
                fail(e)
            } finally {
                val book = lastNote
                lastNote = null
                active = null
                job = null
                status = ""
                if (isActive && book != null) {
                    showClass()
                    if (previews.keys.all { it in previous }) jump(book)
                    else notice("已保存笔记，请先完成压缩包选择")
                }
            }
        }
        job = run
        run.start()
    }

    private fun fail(e: Exception) {
        val hint = resourceHint(e)
        active?.let { send(it.packet("error",hint,0)) }
        notice(hint)
    }

    fun download(browser: ResourceBrowser, items: List<ResourceLink>, target: String) {
        val page = browser.page() ?: throw ResourceProblem("请先打开资源站")
        val agent = browser.view.settings.userAgentString
        resourceCheck(items.size in 1..120, "请勾选 1 至 120 项资料")
        start {
            engine.serial(items) { link ->
                var transfer = ResourceTransfer(browser.site.id,ResourceFiles.filename(link.href,link.disposition,link.mime,link.title))
                active = transfer
                val file = File(root, transfer.id)
                try {
                    resourceCheck(browser.page() == page, "页面已变化，请重新勾选资料")
                    status = "正在下载 " + transfer.name
                    val pending = transfer
                    send(transfer.packet("downloading",status,0))
                    val name = withContext(Dispatchers.IO) {
                        val report: (Int) -> Unit = { pct ->
                            scope.launch {
                                if (active === pending) {
                                    status = pending.name + " · $pct%"
                                    send(pending.packet("downloading",status,pct))
                                }
                            }
                        }
                        if (ResourceUrls.blob(link.href,page)) {
                            engine.gate()
                            browser.blob(link,page,file,report)
                        } else engine.fetch(link,page,agent,{ browser.cookies.getCookie(it) },file,report)
                    }
                    transfer = transfer.copy(name = name)
                    active = transfer
                    send(transfer.packet("ready","下载完成").put("localPath",file.absolutePath))
                    if (ResourceFiles.ext(name) == "zip") {
                        val rows = withContext(Dispatchers.IO) {
                            JSONArray().apply {
                                zip.scan(file).forEach { entry ->
                                    put(jo("entryPath" to entry.entryPath,"name" to entry.name,"size" to entry.size,
                                        "ext" to entry.ext,"supported" to entry.supported))
                                }
                            }
                        }
                        resourceCheck(rows.length() > 0,"压缩包内没有文件")
                        if (previews.size >= 4) previews.remove(previews.keys.first())?.second?.delete()
                        previews[transfer.id] = transfer to file
                        showClass()
                        send(transfer.packet("zip_preview","请勾选要导入的文件")
                            .put("zipEntries",rows).put("localPath",file.absolutePath))
                    } else import(transfer,file,target)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { currentCoroutineContext().ensureActive(); fail(e) }
                finally { if (transfer.id !in previews) file.delete() }
                active = null
            }
        }
    }

    private suspend fun import(transfer: ResourceTransfer, file: File, target: String) {
        status = "正在导入 " + transfer.name
        val cleanTitle = DocumentTitles.clean(transfer.name, "学习资料")
        var importedRefId = ""
        var deduplicated = false
        var syncedBook: Notebook? = null
        suspend fun ensureNotebook(name: String, source: File, preferredRefId: String, openAfter: Boolean): Notebook {
            val existing = withContext(Dispatchers.Main.immediate) {
                preferredRefId.takeIf { it.isNotBlank() }?.let { id ->
                    repo.notebooks.firstOrNull { it.id == id && it.deletedAt == 0L }
                }
            }
            if (existing != null) {
                if (openAfter) withContext(Dispatchers.Main.immediate) { lastNote = existing }
                return existing
            }
            val book = resourceNotebook(app, name, source)
            withContext(Dispatchers.Main.immediate) {
                repo.saveNotes(listOf(book) + repo.notebooks)
                if (openAfter) lastNote = book
            }
            return book
        }
        val receipt = withContext(io) {
            val fileHash = LearningDeduplicator.sha256Hex(file)
            if (target == "canvas") {
                library.findExistingFileByHash(fileHash)?.let { (_, ref) ->
                    if (ref.isNotBlank()) importedRefId = ref
                }
            }
            engine.receive(
                transfer.name, file, target,
                library = { name, source ->
                    val task = currentCoroutineContext()
                    val res = library.importFileWithMeta(
                        name, source, refId = syncedBook?.id.orEmpty(), contentHash = fileHash
                    ) { task.ensureActive() }
                    if (res.refId.isNotBlank()) importedRefId = res.refId
                    deduplicated = res.deduplicated
                    res.docId
                },
                canvas = { name, source ->
                    val book = ensureNotebook(name, source, importedRefId, openAfter = target == "canvas")
                    syncedBook = book
                    book.id
                },
                link = { docId, noteId -> library.bindNotebook(docId, noteId) },
            )
        }
        val msg = when {
            receipt.docId.isNotBlank() && receipt.noteId.isNotBlank() ->
                if (deduplicated) "已加入主界面笔记与资料库（已自动去重复用）" else "已加入主界面笔记与资料库"
            receipt.docId.isNotBlank() ->
                if (deduplicated) "已在资料库中（已自动去重复用）" else "已导入 AI 课堂资料库"
            else -> "已保存为主界面笔记"
        }
        send(transfer.packet("imported", msg, receipt = receipt))
        if (receipt.docId.isNotBlank()) {
            send(withContext(io) { library.sources("$msg · $cleanTitle", receipt.docId) })
        }
        if (target == "library") {
            val savedBook = syncedBook
            if (savedBook != null) recentSynced = savedBook.title to savedBook
            notice(if (savedBook != null) "已加入主界面笔记与资料库：${savedBook.title}" else "已导入 $cleanTitle")
        }
    }

    fun unpack(id: String, selected: List<String>, target: String) {
        val (parent,file) = previews[id] ?: throw ResourceProblem("压缩包预览已过期，请重新下载")
        resourceCheck(selected.size in 1..200, "请勾选要导入的资料")
        start {
            active = parent
            status = "正在读取压缩包"
            var staged = emptyList<Pair<ResourceEntry,File>>()
            try {
                withContext(Dispatchers.IO) {
                    val task = currentCoroutineContext()
                    staged = zip.extract(file,selected,root) { task.ensureActive() }
                }
                var failed = 0
                engine.serial(staged) { (entry,source) ->
                    val child = ResourceTransfer(parent.site,entry.name)
                    active = child
                    try { import(child,source,target) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { fail(e); failed++ }
                    active = parent
                }
                if (failed == 0) {
                    previews.remove(id)
                    file.delete()
                    send(parent.packet("imported","已导入 " + staged.size + " 份资料"))
                } else send(parent.packet("error","有 $failed 份未导入，请只重试未成功的文件"))
            } finally { staged.forEach { it.second.delete() } }
        }
    }

    fun cancel() { job?.cancel(); engine.cancel() }
    fun close() {
        recentSynced = null
        cancel()
        val cleanup = { root.deleteRecursively(); Unit }
        job?.invokeOnCompletion { cleanup() } ?: cleanup()
    }
}
