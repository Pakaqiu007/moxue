package com.allient.folio

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

internal object ResourceFiles {
    const val MAX = 120L shl 20
    val formats = setOf("pdf","txt","md","png","jpg","jpeg","webp","doc","docx","ppt","pptx","zip")
    val notebookFormats = setOf("pdf","txt","md","png","jpg","jpeg","webp","doc","docx","ppt","pptx")
    fun supportsNotebook(name: String) = ext(name) in notebookFormats
    val mimeTypes = mapOf(
        "application/pdf" to "pdf", "text/plain" to "txt", "text/markdown" to "md",
        "image/png" to "png", "image/jpeg" to "jpg", "image/webp" to "webp",
        "application/msword" to "doc", "application/vnd.ms-powerpoint" to "ppt",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
        "application/zip" to "zip", "application/x-zip-compressed" to "zip"
    )
    fun ext(name: String) = name.substringAfterLast('.', "").lowercase()
    fun mime(name: String) = mimeTypes.entries.firstOrNull { it.value == ext(name).replace("jpeg", "jpg") }?.key
        ?: "application/octet-stream"

    private val param = Regex("""(?:^|;)\s*filename(\*?)\s*=\s*(?:"((?:\\.|[^"\\])*)"|([^;]+))""", RegexOption.IGNORE_CASE)
    fun filename(url: String, disposition: String?, mime: String?, title: String = ""): String {
        val values = param.findAll(disposition.orEmpty().take(4096)).associate { match ->
            match.groupValues[1] to match.groupValues[2].ifEmpty { match.groupValues[3] }.trim()
                .replace(Regex("""\\(["\\])"""), "$1")
        }
        val extended = values["*"]?.split('\'', limit = 3)?.takeIf { it.size == 3 }?.let { parts ->
            val charset = parts[0].uppercase().takeIf { it in setOf("UTF-8","GBK","ISO-8859-1") }
            charset?.let { runCatching { URLDecoder.decode(parts[2].replace("+","%2B"), it) }.getOrNull() }
        }
        val path = ResourceUrls.parse(url)?.pathSegments?.lastOrNull()
        val options = listOfNotNull(extended, values[""], path, title).map {
            it.substringAfterLast('/').substringAfterLast('\\')
                .replace(Regex("""[\p{Cc}\p{Cf}:*?"<>|]"""), "").trim().trim('.').takeLast(140)
        }.filter { it.isNotBlank() }
        val best = options.firstOrNull { ext(it) in formats } ?: options.firstOrNull() ?: "学习资料"
        val suffix = mimeTypes[mime.orEmpty().substringBefore(';').trim().lowercase()]
        return if (ext(best) in formats || suffix == null) best else "$best.$suffix"
    }

    fun validate(name: String, file: File) {
        val ext = ext(name)
        resourceCheck(ext in formats, "暂不支持这个格式，请在网页选择 PDF、文档、图片或 ZIP")
        resourceCheck(file.length() in 1..MAX, "文件为空或超过 120 MiB，请分开下载")
        val header = file.inputStream().use { input ->
            val bytes = ByteArray(2048)
            String(bytes, 0, input.read(bytes).coerceAtLeast(0), Charsets.ISO_8859_1)
        }
        val isText = ext == "txt" || ext == "md"
        val htmlHit = if (isText) {
            Regex("""(?i)^\s*(?:<!--[\s\S]*?-->\s*)*<(?:!doctype\s+html|html\b|head\b|body\b)""").containsMatchIn(header)
        } else {
            Regex("""(?i)<(?:!doctype\s+html|html\b|head\b|body\b|form\b)""").containsMatchIn(header)
        }
        resourceCheck(!htmlHit, VERIFY)
        resourceCheck(when (ext) {
            "pdf" -> "%PDF-" in header
            "docx","pptx","zip" -> header.startsWith("PK")
            "png" -> header.startsWith("\u0089PNG")
            "jpg","jpeg" -> header.startsWith("\u00ff\u00d8")
            "webp" -> header.startsWith("RIFF") && header.substring(8.coerceAtMost(header.length)).startsWith("WEBP")
            "ppt","doc" -> header.startsWith("\u00d0\u00cf")
            else -> '\u0000' !in header
        }, VERIFY)
    }
    const val VERIFY = "这里可能需要登录或验证，请在当前网页完成后再点下载"
}

internal data class ResourceLink(val href: String, val title: String = "", val disposition: String = "", val mime: String = "")
internal data class ResourceReceipt(val docId: String = "", val noteId: String = "")

/** Single queue shared by direct, Blob and ZIP intake. Redirects also pass through the request gate. */
internal class ResourceDownloadEngine(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val wait: suspend (Long) -> Unit = { delay(it) }
) {
    private val lock = Mutex()
    private var nextRequest: Long? = null
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).readTimeout(40,TimeUnit.SECONDS).callTimeout(4,TimeUnit.MINUTES).build()
    @Volatile private var current: Call? = null
    fun cancel() = current?.cancel()

    suspend fun <T> serial(items: List<T>, action: suspend (T) -> Unit) = lock.withLock {
        for (item in items) {
            currentCoroutineContext().ensureActive()
            action(item)
        }
    }

    internal suspend fun gate() {
        nextRequest?.let {
            val remaining = it - clock()
            if (remaining > 0) wait(remaining)
        }
        currentCoroutineContext().ensureActive()
        nextRequest = clock() + 650
    }

    suspend fun receive(
        name: String, file: File, target: String,
        library: suspend (String, File) -> String, canvas: suspend (String, File) -> String,
        link: suspend (docId: String, noteId: String) -> Unit = { _, _ -> },
        syncBoth: Boolean = true,
    ): ResourceReceipt {
        ResourceFiles.validate(name, file)
        currentCoroutineContext().ensureActive()
        return when (target) {
            "library" -> {
                val docId = library(name, file)
                val noteId = if (syncBoth && ResourceFiles.supportsNotebook(name)) {
                    try {
                        canvas(name, file)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        ""
                    }
                } else ""
                if (docId.isNotBlank() && noteId.isNotBlank()) link(docId, noteId)
                ResourceReceipt(docId = docId, noteId = noteId)
            }
            "canvas" -> {
                val noteId = canvas(name, file)
                val docId = if (syncBoth) {
                    try {
                        library(name, file)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        ""
                    }
                } else ""
                if (docId.isNotBlank() && noteId.isNotBlank()) link(docId, noteId)
                ResourceReceipt(docId = docId, noteId = noteId)
            }
            else -> throw ResourceProblem("请选择导入位置")
        }
    }

    suspend fun fetch(
        link: ResourceLink, page: HttpUrl, userAgent: String, cookie: (String) -> String?,
        output: File, progress: (Int) -> Unit
    ): String {
        var url = ResourceUrls.parse(link.href)?.let { ResourceUrls.githubRaw(it) ?: it }
            ?: throw ResourceProblem("请在网页中选择下载链接")
        repeat(6) {
            gate()
            val request = Request.Builder().url(url).header("User-Agent", userAgent)
            if (ResourceUrls.same(page,url)) {
                cookie(url.toString())?.takeIf { it.isNotBlank() }?.let { request.header("Cookie", it) }
                request.header("Referer", ResourceUrls.origin(page) + "/")
            }
            val call = client.newCall(request.build())
            current = call
            try {
                currentCoroutineContext().ensureActive()
                call.execute().use { response ->
                    if (response.isRedirect) {
                        val next = response.header("Location")?.let { url.resolve(it) }
                            ?.let { ResourceUrls.parse(it.toString()) } ?: throw ResourceProblem(ResourceFiles.VERIFY)
                        resourceCheck(!url.isHttps || next.isHttps, ResourceFiles.VERIFY)
                        url = next
                    } else {
                        val body = response.body ?: throw ResourceProblem(ResourceFiles.VERIFY)
                        val mime = body.contentType()?.let { it.type + "/" + it.subtype } ?: link.mime
                        resourceCheck(response.code == 200 && mime !in setOf("text/html","application/xhtml+xml","application/json"), ResourceFiles.VERIFY)
                        val length = body.contentLength()
                        resourceCheck(length <= ResourceFiles.MAX, "文件超过 120 MiB，请拆分后下载")
                        val name = ResourceFiles.filename(url.toString(), response.header("Content-Disposition") ?: link.disposition,
                            mime, link.title)
                        val buffer = ByteArray(65536)
                        var bytes = 0L
                        var last = 0
                        body.byteStream().use { input ->
                            output.outputStream().use { sink ->
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    bytes += n
                                    resourceCheck(bytes <= ResourceFiles.MAX, "文件超过 120 MiB，请拆分后下载")
                                    sink.write(buffer, 0, n)
                                    if (length > 0) {
                                        val pct = (bytes * 100 / length).toInt().coerceAtMost(99)
                                        if (pct >= last + 3) { last = pct; progress(pct) }
                                    }
                                }
                            }
                        }
                        resourceCheck(length < 0 || length == bytes, "下载中断，请重新下载")
                        ResourceFiles.validate(name, output)
                        return name
                    }
                }
            } finally { current = null }
        }
        throw ResourceProblem(ResourceFiles.VERIFY)
    }
}
