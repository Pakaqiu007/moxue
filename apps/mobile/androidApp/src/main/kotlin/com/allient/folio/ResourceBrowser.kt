package com.allient.folio

import android.annotation.SuppressLint
import android.content.Context
import android.util.Base64
import android.webkit.*
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import okhttp3.HttpUrl
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume

private fun isolated() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
private fun profileName(id: String) = "ResourceHub-$id"

internal fun clearResourceSession(site: ResourceSite, complete: (String) -> Unit) {
    val profile = if (isolated()) ProfileStore.getInstance().getOrCreateProfile(profileName(site.id)) else null
    val cookies = profile?.cookieManager ?: CookieManager.getInstance()
    val storage = profile?.webStorage ?: WebStorage.getInstance()
    val url = ResourceUrls.parse(site.url)!!
    val origin = ResourceUrls.origin(url)
    val done = Runnable { complete("本站登录状态已清除") }
    when {
        WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA) -> {
            if (profile != null) WebStorageCompat.deleteBrowsingData(storage, done)
            else WebStorageCompat.deleteBrowsingDataForSite(storage, origin, done)
        }
        profile != null -> {
            storage.deleteAllData()
            cookies.removeAllCookies { cookies.flush(); done.run() }
        }
        else -> {
            // Legacy shared profile: never remove cookies or storage belonging to other sites.
            storage.deleteOrigin(origin)
            val paths = mutableSetOf("/")
            for (address in listOf(site.url,site.lastUrl)) {
                var prefix = ""
                ResourceUrls.parse(address)!!.encodedPath.split('/').drop(1).forEach {
                    prefix += "/$it"
                    paths += prefix
                    paths += "$prefix/"
                }
                cookies.getCookie(address).orEmpty().split(';').map { it.substringBefore('=').trim() }
                    .filter { it.matches(Regex("[A-Za-z0-9_.-]+")) }.forEach { key ->
                        paths.take(24).forEach { path ->
                            cookies.setCookie(address, "$key=; Max-Age=0; Path=$path")
                            cookies.setCookie(address, "$key=; Max-Age=0; Path=$path; Domain=" + url.host)
                        }
                    }
            }
            cookies.flush()
            complete("已清理本站可见数据。旧版 WebView 可能保留部分登录信息，请在网页确认退出")
        }
    }
}

/**
 * Tracks WebView main-frame navigation readiness so background search/snapshot calls
 * never run against `about:blank` or a previous site before `onPageStarted`/`onPageFinished`.
 */
internal class ResourceNavigationState {
    @Volatile private var generation = 0L
    @Volatile private var committed = 0L
    @Volatile private var loading = false
    @Volatile private var startedForGen = false
    @Volatile private var expected: HttpUrl? = null
    @Volatile private var failed = false

    fun currentGen(): Long = generation

    fun beginLoad(target: HttpUrl): Long {
        expected = target
        failed = false
        startedForGen = false
        loading = true
        return ++generation
    }

    fun onPageStarted(url: String?) {
        val parsed = ResourceUrls.parse(url.orEmpty())
        if (parsed != null) {
            failed = false
            startedForGen = true
            loading = true
        } else if (url == "about:blank") {
            loading = true
        }
    }

    fun onPageFinished(url: String?) {
        val parsed = ResourceUrls.parse(url.orEmpty()) ?: return
        val target = expected
        if (!startedForGen && target != null && !ResourceUrls.same(parsed, target)) return
        loading = false
        expected = parsed
        committed = generation
    }

    fun onLoadError() {
        loading = false
        failed = true
        committed = generation
    }

    fun hasError(): Boolean = failed
    fun isLoading(): Boolean = loading || committed < generation

    fun isReady(
        viewUrl: HttpUrl?,
        docHref: String?,
        docReadyState: String?,
        minGen: Long = generation
    ): Boolean {
        if (loading || committed < minGen) return false
        val current = viewUrl ?: return false
        val docUrl = ResourceUrls.parse(docHref.orEmpty()) ?: return false
        if (!ResourceUrls.same(docUrl, current)) return false
        val target = expected
        if (target != null && !ResourceUrls.same(current, target)) return false
        val state = docReadyState.orEmpty()
        return state.contains("complete") || state.contains("interactive")
    }
}

@SuppressLint("SetJavaScriptEnabled")
internal class ResourceBrowser(
    context: Context, val site: ResourceSite, onPage: (String) -> Unit,
    capture: (ResourceLink) -> Unit, notify: (String) -> Unit
) {
    val view = WebView(context).apply {
        layoutParams = android.view.ViewGroup.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT
        )
    }
    val cookies: CookieManager
    private var closed = false
    internal val nav = ResourceNavigationState()
    private val key = "moxue" + UUID.randomUUID().toString().replace("-", "")
    // Retain just the user's most recent Blob link before a SPA revokes it. No native JS interface.
    private val keepBlob = """
        (()=>{if(window.$key)return;
          const state=window.$key={};
          const remember=a=>{
            if(!a || !a.hasAttribute('download') || !a.href.startsWith('blob:'+location.origin+'/'))return false;
            const slot=state.last={url:a.href,name:a.download.slice(0,150)};
            slot.data=fetch(a.href).then(r=>r.blob()).catch(()=>null);
            setTimeout(()=>{if(state.last===slot)delete state.last},120000);
            return true;
          };
          document.addEventListener('click',e=>{
            if(remember(e.target.closest?.('a[href^="blob:"]')))e.preventDefault();
          },true);
          // A detached anchor's click never reaches the document.
          const original=HTMLAnchorElement.prototype.click;
          HTMLAnchorElement.prototype.click=function(){
            if(!this.isConnected && remember(this))return;
            return original.call(this);
          };
        })()
    """.trimIndent()

    init {
        cookies = if (isolated()) {
            val profile = ProfileStore.getInstance().getOrCreateProfile(profileName(site.id))
            profile.serviceWorkerController.serviceWorkerWebSettings.run { allowFileAccess = false; allowContentAccess = false }
            WebViewCompat.setProfile(view, profileName(site.id))
            profile.cookieManager
        } else CookieManager.getInstance()
        cookies.setAcceptThirdPartyCookies(view, true)
        with(view.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            run { savePassword = false; saveFormData = false }
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val raw = request.url.toString()
                if (ResourceUrls.parse(raw) != null) return false
                if (request.isForMainFrame) {
                    if (page()?.let { ResourceUrls.blob(raw, it) } == true) capture(ResourceLink(raw))
                    else notify(ResourceFiles.VERIFY)
                }
                return true
            }
            override fun doUpdateVisitedHistory(view: WebView, url: String?, reload: Boolean) {
                if (!closed && url != null) onPage(url)
            }
            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                if (!closed) {
                    nav.onPageStarted(url)
                    if (url != null) onPage(url)
                }
            }
            override fun onPageFinished(view: WebView, url: String?) {
                if (closed) return
                val resolved = url?.takeIf { ResourceUrls.parse(it) != null } ?: view.url
                nav.onPageFinished(resolved)
                if (page() == null) return
                onPage(view.url.orEmpty())
                view.evaluateJavascript(keepBlob, null)
                cookies.flush()
            }
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!closed && request.isForMainFrame) {
                    nav.onLoadError()
                    notify("页面暂时打不开，请检查网络或使用 HTTPS 网址")
                }
            }
        }
        view.setDownloadListener { url, _, disposition, mime, _ ->
            if (!closed && url != null) capture(ResourceLink(url, "", disposition.orEmpty(), mime.orEmpty()))
        }
    }

    fun load(url: HttpUrl): Long {
        val gen = nav.beginLoad(url)
        view.loadUrl(url.toString())
        return gen
    }

    fun page() = if (closed) null else ResourceUrls.parse(view.url.orEmpty())

    private suspend fun probeDoc(cur: HttpUrl): Pair<String, String>? {
        val raw = runCatching {
            evaluate(cur, "(()=>{return {href:location.href,ready:document.readyState}})()")
        }.getOrNull() ?: return null
        val obj = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return null
        return obj["href"]?.asString.orEmpty() to obj["ready"]?.asString.orEmpty()
    }

    suspend fun waitReady(timeoutMs: Long = 10000L, minGen: Long = nav.currentGen()): HttpUrl {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            currentCoroutineContext().ensureActive()
            if (closed) throw ResourceProblem("页面已关闭，请重新打开资源站")
            if (nav.hasError()) throw ResourceProblem("页面暂时打不开，请检查网络后重试")
            val cur = withContext(Dispatchers.Main.immediate) { page() }
            if (cur != null && !nav.isLoading()) {
                val doc = probeDoc(cur)
                if (doc != null && nav.isReady(cur, doc.first, doc.second, minGen)) return cur
            }
            delay(160)
        }
        val cur = withContext(Dispatchers.Main.immediate) { page() }
        if (cur != null && !nav.isLoading()) {
            val doc = probeDoc(cur)
            if (doc != null && nav.isReady(cur, doc.first, doc.second, minGen)) return cur
        }
        throw ResourceProblem("页面加载较慢，请稍后再试或点打开浏览")
    }
    fun close() {
        closed = true
        view.stopLoading()
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        view.destroy()
    }

    suspend fun evaluate(page: HttpUrl, script: String): String = withContext(Dispatchers.Main.immediate) {
        resourceCheck(page()?.let { ResourceUrls.same(it, page) } == true, "页面已变化，请重新读取资料")
        val result = withTimeoutOrNull(10000) {
            suspendCancellableCoroutine { continuation ->
                view.evaluateJavascript(script) { if (continuation.isActive) continuation.resume(it.orEmpty()) }
            }
        }
        resourceCheck(page()?.let { ResourceUrls.same(it, page) } == true && result != null, "请等待页面加载后重试")
        result.orEmpty()
    }

    // Some WebViews don't call DownloadListener for Blob downloads. Check only the foreground tab.
    suspend fun pendingBlob(): ResourceLink? {
        val page = page() ?: return null
        val result = evaluate(page,"""(()=>{const b=window.$key?.last;
            if(!b||b.reported)return null;b.reported=true;return [b.url,b.name]})()""")
        if (result == "null" || result.length > 9000) return null
        val data = JsonParser.parseString(result).asJsonArray
        val href = data[0].asString
        return if (ResourceUrls.blob(href,page)) ResourceLink(href,data[1].asString.take(150)) else null
    }

    suspend fun blob(link: ResourceLink, page: HttpUrl, file: File, progress: (Int) -> Unit): String {
        resourceCheck(ResourceUrls.blob(link.href,page), ResourceFiles.VERIFY)
        val address = Gson().toJson(link.href)
        val state = "window.$key"
        val task = Gson().toJson(UUID.randomUUID().toString())
        val start = """
            (()=>{const u=$address,s=$state;if(!s)return false;
              const last=s.last?.url===u?s.last:null;
              const job=s.job={id:$task,name:last?.name||''};
              (last?.data||fetch(u).then(r=>r.blob())).then(b=>{
                if(!b||b.size>${ResourceFiles.MAX})job.failed=true;
                else{job.blob=b;job.ready=true}
              }).catch(()=>job.failed=true);return true;
            })()
        """.trimIndent()
        resourceCheck(evaluate(page,start) == "true",ResourceFiles.VERIFY)
        val read = """
            (()=>{const j=$state?.job;if(!j||j.id!==$task||j.failed)return false;
              if(!j.ready||j.busy)return null;
              if(j.chunk){const part=j.chunk;j.chunk=null;return part}
              const b=j.blob;
              if(j.pos===undefined){j.pos=0;return {size:b.size,mime:b.type,name:j.name}}
              j.busy=true;const f=new FileReader();
              f.onload=()=>{j.chunk=f.result.split(',')[1];j.busy=false};
              f.onerror=()=>{j.failed=true};
              f.readAsDataURL(b.slice(j.pos,j.pos+196608));j.pos+=196608;return null;
            })()
        """.trimIndent()
        suspend fun next(): String {
            repeat(160) {
                val result = evaluate(page,read)
                resourceCheck(result != "false" && result.length <= 300000, ResourceFiles.VERIFY)
                if (result != "null") return result
                delay(12)
            }
            throw ResourceProblem(ResourceFiles.VERIFY)
        }
        try {
            val info = JsonParser.parseString(next()).asJsonObject
            val size = info["size"].asLong
            resourceCheck(size in 1..ResourceFiles.MAX, "文件为空或超过 120 MiB")
            val name = ResourceFiles.filename(link.href, link.disposition, info["mime"].asString.ifBlank { link.mime },
                info["name"].asString.ifBlank { link.title })
            var done = 0L
            file.outputStream().use { sink ->
                while (done < size) {
                    val bytes = Base64.decode(JsonParser.parseString(next()).asString, Base64.NO_WRAP)
                    resourceCheck(bytes.size.toLong() == minOf(196608L,size-done), "下载中断，请重试")
                    sink.write(bytes)
                    done += bytes.size
                    progress((done*100/size).toInt())
                }
            }
            ResourceFiles.validate(name,file)
            return name
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                if (page() == page) view.evaluateJavascript("if($state?.job?.id===$task)delete ${state}.job",null)
            }
        }
    }
}
