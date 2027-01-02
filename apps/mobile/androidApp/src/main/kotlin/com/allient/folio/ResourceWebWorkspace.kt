package com.allient.folio

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import org.json.JSONObject

internal class ResourceHub(
    private val context: Context, private val scope: CoroutineScope, io: CoroutineDispatcher,
    library: LearningStore, repo: NotebookViewModel, private val send: (JSONObject) -> Unit,
    jump: (Notebook) -> Unit
) {
    private val prefs = context.getSharedPreferences("resource-sites",Context.MODE_PRIVATE)
    val store = ResourceHubStore(prefs.getString("sites",null)) { prefs.edit().putString("sites",it).apply() }
    var shown by mutableStateOf(false)
    var browser by mutableStateOf<ResourceBrowser?>(null)
        private set
    var address by mutableStateOf("")
        private set
    var pending by mutableStateOf<ResourceLink?>(null)
    private var snapshot: ResourceSnapshot? = null
    private var clearing = false
    val transfers = ResourceTransfers(context,scope,io,library,repo,send,jump,{ shown = false },::notice)

    private fun notice(text: String) {
        if (shown) Toast.makeText(context,text,Toast.LENGTH_SHORT).show()
        else send(jo("type" to "notice","text" to text))
    }
    private fun sites() = send(JSONObject(store.packet().toString()))
    private fun detach() {
        browser?.close()
        browser = null
        shown = false
        pending = null
        snapshot = null
    }
    fun close() { transfers.close(); detach() }
    private fun idle() = resourceCheck(!transfers.busy && !clearing, "请等当前操作完成，或先取消下载")
    private fun current(id: String) = browser?.takeIf { it.site.id == id && it.page() != null }
        ?: throw ResourceProblem("请先打开对应的资源站")
    private fun checked(b: ResourceBrowser) = snapshot?.takeIf {
        it.siteId == b.site.id && b.page()?.let { cur -> ResourceUrls.same(it.page, cur) && it.page.encodedPath == cur.encodedPath } == true
    } ?: throw ResourceProblem("请先读取当前页面的资料")
    private fun target(d: JSONObject) = d.optString("target").also {
        resourceCheck(it == "library" || it == "canvas","请选择导入位置")
    }

    private fun ensureLaidOut(b: ResourceBrowser) {
        val v = b.view
        if (v.width > 0 && v.height > 0) return
        val dm = context.resources.displayMetrics
        val w = dm.widthPixels.coerceAtLeast(1080)
        val h = dm.heightPixels.coerceAtLeast(720)
        v.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        v.layout(0, 0, w, h)
    }

    private fun open(id: String, override: String, showDialog: Boolean = true): ResourceBrowser {
        idle()
        val site = store.get(id)
        val url = ResourceUrls.parse(override.ifBlank { site.lastUrl }) ?: throw ResourceProblem("请使用 HTTP 或 HTTPS 网址")
        val existing = browser?.takeIf { it.site.id == id }
        val active = if (existing == null) {
            detach()
            address = ResourceUrls.display(url)
            ResourceBrowser(context,site,{ raw ->
                val page = ResourceUrls.parse(raw)
                if (page != null) {
                    if (address != ResourceUrls.display(page)) pending = null
                    if (snapshot?.page != page) snapshot = null
                    address = ResourceUrls.display(page)
                    store.visit(id,raw)
                }
                if (page == null) pending = null
            },{ link ->
                val page = browser?.page()
                if (page != null && (ResourceUrls.parse(link.href) != null || ResourceUrls.blob(link.href,page))) {
                    if (pending == null) pending = link
                    shown = true
                } else notice(ResourceFiles.VERIFY)
            },::notice).also {
                browser = it
                ensureLaidOut(it)
            }
        } else existing
        store.select(id)
        if (showDialog) shown = true
        if (existing == null || override.isNotBlank()) active.load(url)
        sites()
        return active
    }

    private suspend fun read(b: ResourceBrowser, searchQuery: String = "", hideBrowser: Boolean = true) {
        ensureLaidOut(b)
        var lastErr: Exception? = null
        repeat(2) { attempt ->
            try {
                val page = b.waitReady(if (attempt == 0) 6000L else 4000L)
                val json = b.evaluate(page, ResourcePageExtractor.script)
                val result = withContext(Dispatchers.Default) { ResourcePageExtractor.parse(b.site.id, page, json, searchQuery) }
                val latest = b.page()
                resourceCheck(b === browser && latest != null && ResourceUrls.same(latest, page), "请重新读取当前页面")
                snapshot = if (latest == page) result else result.copy(page = latest ?: page)
                if (hideBrowser) shown = false
                send(JSONObject(result.packet.toString()))
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: ResourceProblem) {
                lastErr = e
                if (attempt == 0 && b === browser) delay(350) else throw e
            }
        }
        throw lastErr ?: ResourceProblem("请重新读取当前页面")
    }

    private fun parseJsObj(raw: String) = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()

    private suspend fun siteSearch(id: String, query: String) {
        val cleanQuery = query.trim().take(160)
        resourceCheck(cleanQuery.isNotEmpty(), "请输入要搜索的课程或资料关键词")
        val b = browser?.takeIf { it.site.id == id } ?: open(id, "", showDialog = false)
        ensureLaidOut(b)
        var page = b.waitReady(10000L)
        // Allow SPA initial hydration to finish if still showing loading spinner.
        repeat(10) {
            val st = parseJsObj(runCatching { b.evaluate(page, ResourcePageExtractor.searchStateScript) }.getOrDefault(""))
            if (st != null && st.get("loading")?.asBoolean != true) return@repeat
            delay(250)
            page = b.page() ?: page
        }
        var prepared = "none"
        repeat(4) {
            page = b.waitReady(8000L)
            val beforeHref = runCatching { b.evaluate(page, "location.href") }.getOrDefault("")
            val prep = parseJsObj(runCatching { b.evaluate(page, ResourcePageExtractor.prepareSearchScript) }.getOrDefault(""))
            prepared = prep?.get("state")?.asString.orEmpty()
            when (prepared) {
                "ready", "need_login", "none" -> return@repeat
                "navigating" -> {
                    // Wait for SPA/MPA navigation (e.g. fireworks / -> /lessons or hitwh #home -> #library) to settle.
                    val startNav = System.nanoTime()
                    while ((System.nanoTime() - startNav) / 1_000_000L < 5500L) {
                        delay(220)
                        val cur = b.page() ?: continue
                        if (b.nav.isLoading()) continue
                        val afterHref = runCatching { b.evaluate(cur, "location.href") }.getOrDefault("")
                        val st = parseJsObj(runCatching { b.evaluate(cur, ResourcePageExtractor.searchStateScript) }.getOrDefault(""))
                        val stillLoading = st?.get("loading")?.asBoolean == true
                        if (!stillLoading && afterHref.isNotBlank() && afterHref != beforeHref) {
                            delay(250)
                            break
                        }
                    }
                    page = b.waitReady(8000L)
                }
                "opening" -> delay(550)
            }
        }
        if (prepared == "need_login") {
            shown = true
            send(jo(
                "type" to "resourceSearchState", "siteId" to id, "query" to cleanQuery,
                "status" to "need_login", "message" to "此资源站需先登录才能搜索全部资料，已为你打开页面"
            ))
            notice("请先在网页完成登录，再执行全站搜索")
            return
        }
        if (prepared != "ready") {
            read(b, hideBrowser = true)
            send(jo(
                "type" to "resourceSearchState", "siteId" to id, "query" to cleanQuery,
                "status" to "no_search_box", "message" to "当前页面未提供站内搜索框，已刷新本页目录供筛选"
            ))
            return
        }
        page = b.page() ?: b.waitReady(5000L)
        val submit = parseJsObj(b.evaluate(page, ResourcePageExtractor.submitSearch(cleanQuery)))
        if (submit?.get("ok")?.asBoolean != true) {
            val st = submit?.get("state")?.asString.orEmpty()
            if (st == "need_login") {
                shown = true
                send(jo(
                    "type" to "resourceSearchState", "siteId" to id, "query" to cleanQuery,
                    "status" to "need_login", "message" to "此资源站需先登录才能搜索全部资料，已为你打开页面"
                ))
                return
            }
            throw ResourceProblem("未找到可用的站内搜索框，请点打开浏览手动搜索")
        }
        val beforeSig = submit.get("beforeSig")?.asString.orEmpty()
        val beforeValue = submit.get("beforeValue")?.asString.orEmpty()
        var lastSig = beforeSig
        var seenLoading = false
        var sigChanged = false
        var stableSince = 0L
        val started = System.nanoTime()
        while ((System.nanoTime() - started) / 1_000_000L < 6800L) {
            delay(200)
            val curPage = b.page() ?: continue
            if (b.nav.isLoading()) {
                seenLoading = true
                stableSince = 0L
                continue
            }
            val st = parseJsObj(runCatching { b.evaluate(curPage, ResourcePageExtractor.searchStateScript) }.getOrDefault("")) ?: continue
            if (st.get("loginRequired")?.asBoolean == true) {
                shown = true
                send(jo(
                    "type" to "resourceSearchState", "siteId" to id, "query" to cleanQuery,
                    "status" to "need_login", "message" to "此资源站需先登录才能搜索全部资料，已为你打开页面"
                ))
                return
            }
            val loading = st.get("loading")?.asBoolean == true
            val sig = st.get("sig")?.asString.orEmpty()
            val nowMs = (System.nanoTime() - started) / 1_000_000L
            if (loading) {
                seenLoading = true
                stableSince = 0L
                lastSig = sig
                continue
            }
            if (sig != beforeSig) sigChanged = true
            if (sig == lastSig) {
                if (stableSince == 0L) stableSince = nowMs
                val settled = nowMs - stableSince >= 350L
                if ((seenLoading || sigChanged) && settled) break
                if (!seenLoading && !sigChanged && nowMs >= 2400L) break
            } else {
                stableSince = nowMs
            }
            lastSig = sig
        }
        val pageNow = b.waitReady(5000L)
        val json = b.evaluate(pageNow, ResourcePageExtractor.script)
        val result = withContext(Dispatchers.Default) { ResourcePageExtractor.parse(b.site.id, pageNow, json, cleanQuery) }
        val sameAsPreviousQuery = beforeValue.equals(cleanQuery, ignoreCase = true)
        val queryTokens = cleanQuery.lowercase().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        val anyMatch = result.items.any { item ->
            val hay = (item.title + " " + item.tags.joinToString(" ") + " " + item.meta + " " + item.ext).lowercase()
            queryTokens.all { hay.contains(it) }
        }
        val searchEffective = seenLoading || sigChanged || sameAsPreviousQuery || anyMatch || result.items.isEmpty()
        if (!searchEffective) {
            snapshot = result
            send(jo(
                "type" to "resourceSearchState", "siteId" to id, "query" to cleanQuery,
                "status" to "unresponsive",
                "message" to "网页未响应本次站内搜索，可点「打开浏览」直接在该页搜索"
            ))
            return
        }
        snapshot = result
        shown = false
        send(JSONObject(result.packet.toString()))
        send(jo(
            "type" to "resourceSearchState", "siteId" to id, "query" to cleanQuery,
            "status" to "done", "count" to result.items.size
        ))
    }

    private suspend fun navigate(d: JSONObject, id: String) {
        if (d.has("searchQuery") && d.optString("searchQuery").isNotBlank()) {
            siteSearch(id, d.optString("searchQuery"))
            return
        }
        val b = current(id)
        val page = b.page()!!
        shown = true
        if (d.has("itemIdx") || d.optString("href").isNotBlank()) {
            val href = d.optString("href")
            val idx = if (d.has("itemIdx")) d.getInt("itemIdx") else null
            if (idx == null && snapshot == null) {
                val url = ResourceUrls.parse(href) ?: throw ResourceProblem("请检查网页链接")
                resourceCheck(ResourceUrls.same(url,page),"请在网页打开外部链接")
                b.load(url)
                return
            }
            val item = checked(b).resolve(idx, href)
            val dest = ResourceUrls.parse(item.href.ifBlank { item.raw })
            if (dest != null) b.load(dest)
            else resourceCheck(b.evaluate(page,ResourcePageExtractor.click(item)) == "true", "文件位置已变化，请重新读取")
        }
    }

    fun handle(d: JSONObject) {
        scope.launch {
            val type = d.optString("type")
            val id = d.optString("siteId").ifBlank { store.active }
            try {
                when (type) {
                    "resourceListSites" -> sites()
                    "resourceSaveSite" -> {
                        idle()
                        val key = d.optString("id")
                        store.save(key,d.getString("name"),d.getString("url"))
                        if (browser?.site?.id == key) detach()
                        sites()
                    }
                    "resourceDeleteSite" -> {
                        idle()
                        val key = d.getString("id")
                        if (browser?.site?.id == key) detach()
                        store.delete(key)
                        sites()
                    }
                    "resourceOpenSite" -> open(id,d.optString("url"), showDialog = true)
                    "resourceSnapshotPage" -> {
                        val b = browser?.takeIf { it.site.id == id && it.page() != null }
                            ?: open(id, "", showDialog = false).also { it.waitReady(8000L) }
                        read(b)
                    }
                    "resourceSiteSearch" -> siteSearch(id, d.optString("query"))
                    "resourceNavigate" -> navigate(d,id)
                    "resourceDownloadItems" -> {
                        val b = current(id)
                        val list = d.getJSONArray("items")
                        resourceCheck(list.length() in 1..120,"请先勾选资料")
                        val items = (0 until list.length()).map { n ->
                            val row = list.getJSONObject(n)
                            val idx = if (row.has("idx") && !row.isNull("idx")) row.getInt("idx") else null
                            val href = row.optString("href")
                            if (idx == null && snapshot == null) {
                                val url = ResourceUrls.parse(href) ?: throw ResourceProblem("请检查下载链接")
                                resourceCheck(ResourceUrls.same(url,b.page()!!),"请先读取本页资料并选择下载链接")
                                ResourceLink(url.toString(),row.optString("title").take(150))
                            } else {
                                val item = checked(b).resolve(idx,href)
                                resourceCheck(item.raw.isNotBlank() && item.kind != "folder","请打开文件后点击网页下载按钮")
                                ResourceLink(item.raw,item.title)
                            }
                        }.distinctBy { it.href }
                        transfers.download(b,items,target(d))
                    }
                    "resourceImportZipEntries" -> {
                        val rows = d.getJSONArray("entries")
                        resourceCheck(rows.length() in 1..200,"请勾选压缩包内的资料")
                        transfers.unpack(d.getString("downloadId"),List(rows.length()) { rows.getString(it) },target(d))
                    }
                    "resourceClearSiteSession" -> {
                        idle()
                        val site = store.get(id)
                        if (browser?.site?.id == id) detach()
                        clearing = true
                        try {
                            clearResourceSession(site) { text -> clearing = false; notice(text); sites() }
                        } catch (e: Exception) { clearing = false; throw e }
                    }
                    "resourceCancelDownload" -> transfers.cancel()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val text = resourceHint(e)
                when (type) {
                    "resourceDownloadItems", "resourceImportZipEntries" ->
                        send(jo("type" to "resourceDownloadState","status" to "error","siteId" to id,
                            "downloadId" to d.optString("downloadId"),"progress" to 0,"message" to text,"error" to text))
                    "resourceSiteSearch" ->
                        send(jo("type" to "resourceSearchState","siteId" to id,"query" to d.optString("query"),
                            "status" to "error","message" to text))
                    else -> notice(text)
                }
            }
        }
    }

    fun accept(target: String) {
        val item = pending ?: return
        try {
            transfers.download(browser ?: return,listOf(item),target)
            pending = null
        } catch (e: Exception) { notice(resourceHint(e)) }
    }
}

@Composable
internal fun ResourceWebWorkspace(hub: ResourceHub) {
    DisposableEffect(hub) { onDispose { hub.close() } }
    val browser = hub.browser ?: return
    if (!hub.shown) return
    var menu by remember(browser) { mutableStateOf(false) }
    var confirm by remember(browser) { mutableStateOf(false) }
    val view = browser.view
    LaunchedEffect(browser) {
        while (isActive) {
            delay(750)
            if (view.isShown && view.hasWindowFocus() && hub.pending == null && !hub.transfers.busy) {
                try {
                    val link = browser.pendingBlob()
                    if (hub.pending == null && link != null) hub.pending = link
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Navigations can invalidate an in-flight evaluation. */ }
            }
        }
    }
    fun action(type: String, id: String = browser.site.id) = hub.handle(jo("type" to type,"siteId" to id))
    Dialog(
        onDismissRequest = { if (view.canGoBack()) view.goBack() else hub.shown = false },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
            decorFitsSystemWindows = false
        )
    ) {
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            dialogWindow?.let { w ->
                w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
                @Suppress("DEPRECATION")
                w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
        }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box {
                        FilledTonalButton({ menu = true }) { Text(browser.site.name.take(12) + " ▾",maxLines = 1) }
                        DropdownMenu(menu,{ menu = false }) {
                            hub.store.list().forEach { site ->
                                DropdownMenuItem({ Text(site.name) },{ menu = false; action("resourceOpenSite",site.id) })
                            }
                        }
                    }
                    Text(hub.address,Modifier.weight(1f).padding(horizontal = 12.dp),maxLines = 1,
                        style = MaterialTheme.typography.bodySmall,overflow = TextOverflow.Ellipsis)
                    TextButton({ hub.shown = false }) { Text("收起") }
                }
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ if (view.canGoBack()) view.goBack() }) { Text("返回") }
                    TextButton({ if (view.canGoForward()) view.goForward() }) { Text("前进") }
                    TextButton({ view.reload() }) { Text("刷新") }
                    Button({ action("resourceSnapshotPage") }) { Text("AI 挑本页资料") }
                    TextButton({ confirm = true }) { Text("清除本站登录态") }
                }
                HorizontalDivider()
                key(browser) {
                    AndroidView(
                        factory = {
                            (view.parent as? ViewGroup)?.removeView(view)
                            view.layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            view
                        },
                        update = { wv ->
                            val lp = wv.layoutParams
                            if (lp == null || lp.width != ViewGroup.LayoutParams.MATCH_PARENT || lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                                wv.layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                            }
                        },
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        onRelease = { (it.parent as? ViewGroup)?.removeView(it) }
                    )
                }
                if (hub.transfers.busy) {
                    Row(Modifier.padding(horizontal = 16.dp),verticalAlignment = Alignment.CenterVertically) {
                        Text(hub.transfers.status,Modifier.weight(1f),maxLines = 1,overflow = TextOverflow.Ellipsis)
                        TextButton({ hub.transfers.cancel() }) { Text("取消下载") }
                    }
                }
                if (hub.pending == null && !hub.transfers.busy) {
                    hub.transfers.recentSynced?.let { (title, _) ->
                        Surface(tonalElevation = 4.dp) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("《$title》已加入主界面笔记与资料库", Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Button({ hub.transfers.openRecentSynced() }) { Text("打开手写") }
                                TextButton({ hub.transfers.dismissRecentSynced() }) { Text("关闭") }
                            }
                        }
                    }
                }
                hub.pending?.let { link ->
                    val name = ResourceFiles.filename(link.href,link.disposition,link.mime,link.title)
                    Surface(tonalElevation = 4.dp) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text("已捕获《$name》",maxLines = 2,overflow = TextOverflow.Ellipsis)
                            Text(ResourceUrls.parse(link.href)?.host ?: "本页文件",style = MaterialTheme.typography.labelSmall)
                            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button({ hub.accept("library") },enabled = !hub.transfers.busy) { Text("导入资料库与笔记") }
                                FilledTonalButton({ hub.accept("canvas") },enabled = !hub.transfers.busy) { Text("直接开写") }
                                TextButton({ hub.pending = null }) { Text("忽略") }
                            }
                        }
                    }
                }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("清除本站登录态？") },text = { Text("将关闭「" + browser.site.name + "」并清理本站数据。已导入的资料会保留。") },
        confirmButton = { TextButton({ confirm = false; action("resourceClearSiteSession") }) { Text("清除") } },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
}
