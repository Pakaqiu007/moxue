package com.allient.folio

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.HttpUrl

internal data class ResourceCandidate(
    val idx: Int, val title: String, val href: String, val raw: String, val kind: String,
    val ext: String, val size: String, val meta: String, val downloadable: Boolean,
    val tags: List<String> = emptyList()
)
internal data class ResourceSnapshot(
    val siteId: String, val page: HttpUrl, val items: List<ResourceCandidate>, val packet: JsonObject
) {
    fun resolve(idx: Int?, href: String): ResourceCandidate {
        val item = if (idx != null) items.singleOrNull { it.idx == idx }
            else items.singleOrNull { href.isNotEmpty() && (it.href == href || it.raw == href) }
        return item?.takeIf { href.isEmpty() || href == it.href || href == it.raw }
            ?: throw ResourceProblem("页面已变化，请重新读取并勾选资料")
    }
}

/** No DOM writes, input values, HTML, cookies or page scripts in the snapshot. */
internal object ResourcePageExtractor {
    private val gson = Gson()
    private val noise = Regex("""(?i)^(首页|主页|帮助|注册|退出.*|登录.*|注销.*|登出.*|隐私政策|关于我们|返回上级|上一页|下一页|跳转到主要内容|skip to content|浏览课程资料|分享一份资料|查看我的投稿|阅读分享约定|使用指南|参与分享|致谢|用户协议|版权与授权|投诉与申诉|友站链接|来源核验|公告|赞助|友链|捐助|关于|home|login|logout|sign (in|out|up)|register|privacy|terms|settings|issues|pull requests|actions|security|insights|fork|star|watch|\.{1,2})$|备案|ICP备""")
    private val unsafePath = Regex("""(?i)/(sign[-_]?out|logout|login|oauth|register|delete|remove|unsubscribe)([/#?]|$)""")
    private val githubNoisePath = Regex("""(?i)^/[^/]+/[^/]+/(commit|commits|pull|pulls|issues|actions|security|pulse|graphs|stargazers|forks|watchers|blame|releases|tags|branches|network|compare|wiki)(/|$)""")
    private val skipFragments = setOf("main", "VPContent", "start-of-content", "top", "footer")
    private val extAlias = mapOf(
        "pdf" to "pdf", "doc" to "doc", "docx" to "docx", "word" to "docx",
        "ppt" to "ppt", "pptx" to "pptx", "slides" to "pptx",
        "md" to "md", "markdown" to "md", "txt" to "txt",
        "jpg" to "jpg", "jpeg" to "jpg", "png" to "png", "webp" to "webp", "zip" to "zip"
    )
    private fun clean(text: String, size: Int = 150) =
        text.replace(Regex("""[\s\p{Cc}\p{Cf}]+"""), " ").trim().take(size)
    private fun JsonObject.field(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
    private fun normalizeExt(raw: String): String {
        val cleaned = raw.trim().lowercase().removePrefix(".")
        extAlias[cleaned]?.let { return it }
        val token = Regex("""\b(pdf|docx?|pptx?|md|markdown|txt|jpe?g|png|webp|zip|slides|word)\b""").find(cleaned)?.value
        return token?.let { extAlias[it] }.orEmpty()
    }

    fun parse(siteId: String, page: HttpUrl, json: String, searchQuery: String = ""): ResourceSnapshot {
        resourceCheck(json.length <= 1_800_000, "此页链接较多，请先进入一个文件夹")
        val source = JsonParser.parseString(json).asJsonObject
        val sourceUrl = source.field("url").takeIf { it.isNotEmpty() }?.let { ResourceUrls.parse(it) }
        resourceCheck(source.field("url").isEmpty() || (sourceUrl != null && ResourceUrls.same(sourceUrl, page)), "页面已变化，请重新读取")
        val seen = mutableSetOf<String>()
        val items = mutableListOf<ResourceCandidate>()
        val rows = JsonArray()
        var truncated = source.field("truncated") == "true"
        val input = source.getAsJsonArray("items")
        for ((idx, element) in input.withIndex()) {
            if (idx >= 480) { truncated = true; break }
            if (!element.isJsonObject) continue
            val row = element.asJsonObject
            val title = clean(row.field("title"))
            val href = row.field("href").trim()
            if (title.isBlank() || noise.containsMatchIn(title) || unsafePath.containsMatchIn(href)) continue
            if (href.startsWith('#') && !href.contains('/')) continue
            val blob = ResourceUrls.blob(href, page)
            val url = if (href.isBlank() || blob) null else page.resolve(href)?.let { ResourceUrls.parse(it.toString()) } ?: continue
            if (url == page) continue
            if (url != null) {
                if (unsafePath.containsMatchIn(url.encodedPath)) continue
                if (url.encodedFragment in skipFragments && url.encodedPath == page.encodedPath && ResourceUrls.same(url, page)) continue
                if (url.host.equals("github.com", true) && githubNoisePath.containsMatchIn(url.encodedPath)) continue
            }
            val path = url?.encodedPath.orEmpty()
            val ext = listOf(
                normalizeExt(row.field("ext")),
                ResourceFiles.ext(title),
                ResourceFiles.ext(url?.pathSegments?.lastOrNull().orEmpty())
            ).firstOrNull { it in ResourceFiles.formats }.orEmpty()
            val sizeText = clean(row.field("sizeText"), 32)
            val spaDetail = row.field("spaDetail") == "true" ||
                (url?.encodedFragment?.startsWith("file/") == true)
            val folder = !spaDetail && (row.field("kind") == "folder" || path.contains("/tree/") ||
                (path.endsWith("/") && ext.isEmpty() && sizeText.isEmpty()))
            if (href.isEmpty() && !folder && ext.isEmpty() && sizeText.isEmpty() && row.field("kind") != "file") continue
            val kind = if (folder) "folder" else if (spaDetail || ext.isNotEmpty() || blob || sizeText.isNotEmpty() || row.field("kind") == "file") "file" else "link"
            val githubRawUrl = url?.let(ResourceUrls::githubRaw)
            val raw = githubRawUrl?.toString() ?: url?.toString() ?: href
            val visible = url?.let(ResourceUrls::display).orEmpty()
            val dedupeKey = if (raw.isNotEmpty()) raw else "$title|$sizeText"
            if (!seen.add(dedupeKey)) continue
            if (items.size == 120) { truncated = true; break }
            val direct = when {
                folder || spaDetail -> false
                githubRawUrl != null -> true
                raw.isBlank() || path.contains("/blob/") -> false
                else -> kind == "file" || row.field("downloadable") == "true"
            }
            val tags = row.get("tags")?.takeIf { it.isJsonArray }?.asJsonArray
                ?.filter { it.isJsonPrimitive }
                ?.map { clean(it.asString, 28) }
                ?.filter { it.isNotEmpty() && !noise.containsMatchIn(it) }
                ?.distinct()
                ?.take(10)
                ?: emptyList()
            val meta = clean(row.field("meta"), 120)
            val item = ResourceCandidate(idx, title, visible, raw, kind, ext, sizeText, meta, direct, tags)
            items.add(item)
            rows.add(JsonObject().apply {
                addProperty("idx", idx)
                addProperty("title", title)
                addProperty("kind", kind)
                addProperty("ext", ext)
                addProperty("sizeText", item.size)
                addProperty("href", visible)
                addProperty("downloadable", direct)
                addProperty("meta", item.meta)
                if (tags.isNotEmpty()) {
                    add("tags", JsonArray().apply { tags.forEach { add(it) } })
                }
            })
        }
        val packet = JsonObject().apply {
            addProperty("type", "resourcePageSnapshot")
            addProperty("siteId", siteId)
            addProperty("url", ResourceUrls.display(page))
            addProperty("title", clean(source.field("title")))
            add("breadcrumbs", JsonArray().apply {
                source.get("breadcrumbs")?.takeIf { it.isJsonArray }?.asJsonArray?.take(12)
                    ?.filter { it.isJsonPrimitive }?.map { clean(it.asString, 60) }?.filter { it.isNotEmpty() }?.forEach { add(it) }
            })
            addProperty("searchHint", if (source.field("searchHint").isNotBlank()) "可在站内搜索" else "")
            if (searchQuery.isNotBlank()) addProperty("searchQuery", clean(searchQuery, 120))
            if (source.field("loginRequired") == "true") addProperty("loginRequired", true)
            add("items", rows)
            addProperty("truncated", truncated)
        }
        return ResourceSnapshot(siteId, page, items, packet)
    }

    private val selectors = """
        const visible=e=>{
          if(!e)return false;
          const cs=getComputedStyle(e);
          if(cs.display==='none'||cs.visibility==='hidden'||cs.opacity==='0')return false;
          if(e.closest('[hidden],[aria-hidden=true]'))return false;
          return e.getClientRects().length>0 || innerWidth===0;
        };
        const isLoginBlocked=()=>!!(
          Array.from(document.querySelectorAll('.lock-panel,#auth-form,[data-act="login"]')).some(e=>e.matches('.lock-panel,#auth-form')&&visible(e))
        );
        const searchInput=()=>Array.from(document.querySelectorAll(
          '#library-query,input[type=search],input[name=q],input[name=query],input[name=keyword],input[name=search],input[placeholder*=搜索],input[placeholder*=查找],input[placeholder*=Search i],input[placeholder*="Go to file" i],input[aria-label*=搜索],input[aria-label*=Search i],input[role=searchbox],[role=dialog] input[type=text],[role=dialog] input:not([type])'
        )).find(e=>['text','search',''].includes((e.type||'text').toLowerCase())&&visible(e)&&!e.disabled&&!e.readOnly);
        const searchTrigger=()=>Array.from(document.querySelectorAll(
          'button.search-shortcut,button[data-act=search],button.DocSearch-Button,button[aria-label*="Open Search" i],button[aria-label*="Search" i],button[aria-label*=搜索],.search-btn'
        )).find(e=>visible(e)&&!e.disabled);
        const pickExt=el=>{
          const ic=el.querySelector?.('.file-icon,[data-format],[data-ext]');
          if(!ic)return '';
          return (ic.getAttribute('data-format')||ic.getAttribute('data-ext')||ic.getAttribute('aria-label')||ic.getAttribute('title')||'').slice(0,32);
        };
        const decodeTail=href=>{
          try{
            const u=new URL(href,location.href);
            const seg=u.pathname.split('/').filter(Boolean).pop()||'';
            return decodeURIComponent(seg).slice(0,150);
          }catch{return '';}
        };
        const collect=()=>{
          const items=[],nodes=[];
          const claimed=new Set();
          let count=0;
          const push=(el,obj)=>{
            if(items.length>=480)return;
            items.push(obj);
            nodes.push(el);
          };
          const modalLinks=Array.from(document.querySelectorAll('[role=dialog] a[href],[role=listbox] a[href],.DocSearch-Hit a[href]')).filter(visible);
          for(const a of modalLinks){
            if(++count>3000||items.length>=480)break;
            const title=(a.innerText||a.textContent||a.getAttribute('title')||'').trim().split(/[\r\n\t]/)[0].trim().slice(0,150);
            const href=a.getAttribute('href')?a.href:'';
            if(!title||!href||!/^(https?:|blob:)/i.test(href))continue;
            claimed.add(a);
            push(a,{title,href,kind:'link',ext:'',sizeText:'',meta:'站内搜索结果',tags:[],downloadable:!!a.hasAttribute('download')});
          }
          const cards=document.querySelectorAll('article.file-row,.file-row,.file-card,[data-file-id]');
          for(const card of cards){
            if(++count>3000||items.length>=480)break;
            if(!visible(card)||card.closest('nav,footer,header,aside'))continue;
            const link=card.querySelector('a.file-row-link[href],h3 a[href],h4 a[href],a[href]:not(.author-link):not(.tag)');
            const head=card.querySelector('a.file-row-link,h3 a,h4 a,h3,h4,.file-name,.filename,.name,.title');
            const rawTitle=(head?.innerText||head?.textContent||card.dataset.filename||card.innerText||'').trim().split(/[\r\n\t]/)[0].trim().slice(0,150);
            if(!rawTitle)continue;
            const href=link?.getAttribute('href')?link.href:'';
            if(href && (href.length>4096||!/^(https?:|blob:)/i.test(href)))continue;
            const fullText=(card.innerText||'').slice(0,700);
            const sizeNode=card.querySelector('.size,[class*=size]');
            const sizeText=((sizeNode?.innerText||fullText).match(/\d+(?:\.\d+)?\s*(?:[KMGT]i?B|bytes?)\b/i)?.[0])||'';
            const metaNode=card.querySelector('.meta,[class*=meta]');
            const meta=(metaNode?.innerText||fullText.match(/(?:19|20)\d\d(?:[-/.]\d{1,2}){0,2}/)?.[0]||'').replace(/\s+/g,' ').trim().slice(0,120);
            const tags=Array.from(card.querySelectorAll('.file-tags .file-tag,.file-tag,.tags .tag,.tag-list .tag,.file-tags .tag,button.tag,span.tag,a.tag,[class*=keyword]'))
              .filter(t=>!t.matches('.tag-disclosure,.file-disclosure'))
              .map(t=>(t.innerText||t.textContent||'').replace(/^#\s*/,'').trim()).filter(t=>t&&t.length<=28).slice(0,12);
            const ext=pickExt(card);
            const isFolder=!!card.querySelector('[class*=folder],[data-icon=folder]')||card.dataset.isDir==='true';
            claimed.add(card);
            card.querySelectorAll('*').forEach(ch=>claimed.add(ch));
            push(link||card,{
              title:rawTitle,href,kind:isFolder?'folder':'file',ext,sizeText,meta,tags,
              downloadable:!!link?.hasAttribute('download'),
              spaDetail:(!isFolder && (!href || /#file\//i.test(href)))?'true':''
            });
          }
          const ghRows=document.querySelectorAll('tr.react-directory-row');
          for(const tr of ghRows){
            if(++count>3000||items.length>=480)break;
            if(!visible(tr)||claimed.has(tr))continue;
            const link=tr.querySelector('a[href*="/tree/"],a[href*="/blob/"]');
            if(!link)continue;
            const title=(link.innerText||link.textContent||link.getAttribute('title')||'').trim().split(/[\r\n\t]/)[0].trim().slice(0,150);
            const href=link.href||'';
            if(!title||!href)continue;
            claimed.add(tr);
            tr.querySelectorAll('*').forEach(ch=>claimed.add(ch));
            const isFolder=href.includes('/tree/');
            push(link,{title,href,kind:isFolder?'folder':'file',ext:'',sizeText:'',meta:'',tags:[],downloadable:false});
          }
          const list=document.querySelectorAll('a[href],tr,[role=row],.list-item,.file-item,.folder,.card,[data-filename],[data-path],[role=listitem],.obj-box a,.item,[class*=fileItem],[class*=file-item]');
          for(const el of list){
            if(++count>3000 || items.length>=480) break;
            if(claimed.has(el))continue;
            if(el.closest('nav,footer,header,aside,form,[role=navigation],[aria-hidden=true],.breadcrumb,.breadcrumbs,.docs-toc,.pagination,.library-pager,.skip-link,.VPSkipLink,.footer-links')||!visible(el))continue;
            const link=el.matches('a[href]')?el:el.querySelector('a[href]');
            if(link && link!==el)continue;
            const row=el.closest('tr,[role=row],.file-item,.obj-box,.list-item,li,.card')||el;
            const text=(row.innerText||row.textContent||'').slice(0,500);
            const label=el.querySelector('[data-filename],.filename,.file-name,.name,.title,[class*=fileName],p');
            let title=(el.getAttribute('download')||el.dataset.filename||label?.innerText||el.innerText||el.textContent||el.getAttribute('title')||el.getAttribute('aria-label')||'').trim().split(/[\r\n\t]/)[0].trim().slice(0,150);
            const href=link?.getAttribute('href')?link.href:'';
            if(!title && href) title=decodeTail(href);
            if(!title)continue;
            if(href.length>4096 || (href && !/^(https?:|blob:)/i.test(href)))continue;
            const folder=!!row.querySelector('[class*=folder],[data-icon=folder],svg[aria-label*=irectory]')||el.matches('.folder,[data-type=folder],.hit-folder-tag')||el.dataset.isDir==='true';
            const sizeText=text.match(/\d+(?:\.\d+)?\s*(?:[KMGT]i?B|bytes?)\b/i)?.[0]||'';
            const meta=text.match(/(?:19|20)\d\d(?:[-/.]\d{1,2}){0,2}/)?.[0]||'';
            const ext=pickExt(row);
            push(el,{title,href,kind:folder?'folder':(sizeText||ext)?'file':'link',ext,sizeText,meta,tags:[],downloadable:!!link?.hasAttribute('download')});
          }
          return {items,nodes,truncated:count>3000||items.length>=480};
        };
        const isClearBtn=b=>{
          if(!b)return true;
          const t=(b.getAttribute('type')||'').toLowerCase();
          if(t==='button'||t==='reset')return true;
          const sig=((b.id||'')+' '+(b.className||'')+' '+(b.getAttribute('aria-label')||'')+' '+(b.getAttribute('title')||'')+' '+(b.innerText||'')).toLowerCase();
          return /clear|reset|close|cancel|remove|清空|清除|取消|关闭|删除/.test(sig);
        };
        const findSubmitBtn=form=>{
          if(!form)return null;
          const all=Array.from(form.querySelectorAll('button,input[type=submit]')).filter(b=>visible(b)&&!b.disabled&&!isClearBtn(b));
          return all.find(b=>(b.getAttribute('type')||'').toLowerCase()==='submit'||/执行搜索|submit|search|搜索/i.test((b.getAttribute('aria-label')||'')+' '+(b.innerText||'')))||all[0]||null;
        };
        const listSig=()=>{
          const {items}=collect();
          const head=items.slice(0,8).map(x=>x.title+'|'+x.sizeText).join('\n');
          const countEl=document.querySelector('.result-count');
          const emptyEl=document.querySelector('#file-results .empty,.empty');
          return items.length+'::'+(countEl?.innerText?.trim()||'')+'::'+(emptyEl&&visible(emptyEl)?emptyEl.innerText.trim().slice(0,40):'')+'::'+head;
        };
    """.trimIndent()

    val script = """
        (()=>{ $selectors
          const {items,truncated}=collect();
          const breadcrumbs=Array.from(document.querySelectorAll('.breadcrumb a,.breadcrumbs a,[aria-label*=breadcrumb i] a,[class*=breadcrumb] span')).slice(0,12).map(e=>e.innerText?.slice(0,60)||'');
          const hasSearch=!!(searchInput()||searchTrigger());
          return {url:location.href,title:document.title.slice(0,150),breadcrumbs,searchHint:hasSearch?'yes':'',loginRequired:isLoginBlocked()?'true':'',items,truncated};
        })()
    """.trimIndent()

    val prepareSearchScript = """
        (()=>{ $selectors
          if(searchInput())return {state:'ready'};
          if(isLoginBlocked())return {state:'need_login'};
          if(/hitwh\.space$/i.test(location.hostname)){
            if(document.querySelector('[data-act="login"]') && !document.querySelector('.account-menu,[data-act="logout"]'))return {state:'need_login'};
            if(location.hash!=='#library'){
              location.hash='#library';
              return {state:'navigating'};
            }
          }
          if(/fireworks\.jwyihao\.top$/i.test(location.hostname) && !location.pathname.startsWith('/lessons')){
            const link=document.querySelector('a[href="/lessons"]');
            if(link){link.click();return {state:'navigating'};}
            location.href='/lessons';
            return {state:'navigating'};
          }
          const btn=searchTrigger();
          if(btn){btn.click();return {state:'opening'};}
          return {state:'none'};
        })()
    """.trimIndent()

    val searchStateScript = """
        (()=>{ $selectors
          const loading=Array.from(document.querySelectorAll('.loading,[aria-busy=true],.spinner')).some(visible);
          const {items}=collect();
          const inp=searchInput();
          const empty=!!(document.querySelector('#file-results .empty') && visible(document.querySelector('#file-results .empty')));
          return {loading,loginRequired:isLoginBlocked(),sig:listSig(),count:items.length,inputValue:inp?inp.value:'',empty};
        })()
    """.trimIndent()

    fun submitSearch(query: String) = """
        (()=>{ $selectors
          const e=searchInput();
          if(!e)return {ok:false,state:isLoginBlocked()?'need_login':'none'};
          const beforeSig=listSig();
          const beforeValue=(e.value||'').trim();
          e.focus();
          const setter=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value')?.set;
          if(setter)setter.call(e,${gson.toJson(query.take(160))});
          else e.value=${gson.toJson(query.take(160))};
          e.dispatchEvent(new Event('input',{bubbles:true}));
          e.dispatchEvent(new Event('change',{bubbles:true}));
          const form=e.form||e.closest('form');
          let submitted=false;
          if(form){
            const submitBtn=findSubmitBtn(form);
            if(typeof form.requestSubmit==='function'){
              try{
                if(submitBtn)form.requestSubmit(submitBtn);
                else form.requestSubmit();
                submitted=true;
              }catch{}
            }
            if(!submitted && submitBtn){submitBtn.click();submitted=true;}
            if(!submitted){form.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}));submitted=true;}
          }
          if(!submitted){
            const ev={key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true};
            e.dispatchEvent(new KeyboardEvent('keydown',ev));
            e.dispatchEvent(new KeyboardEvent('keypress',ev));
            e.dispatchEvent(new KeyboardEvent('keyup',ev));
          }
          return {ok:true,beforeSig,beforeValue,hadForm:!!form};
        })()
    """.trimIndent()

    fun click(item: ResourceCandidate) = """
        (()=>{ $selectors
          const {items,nodes}=collect(),i=${item.idx};
          const cand=items[i];
          if(!cand||cand.title!==${gson.toJson(item.title)})return false;
          nodes[i].click();return true;
        })()
    """.trimIndent()

    fun search(query: String) = """
        (()=>{ $selectors
          const e=searchInput();if(!e)return false;
          e.focus();Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value').set.call(e,${gson.toJson(query.take(160))});
          e.dispatchEvent(new Event('input',{bubbles:true}));
          e.dispatchEvent(new Event('change',{bubbles:true}));
          const form=e.form||e.closest('form');
          if(form){
            const submitBtn=findSubmitBtn(form);
            if(typeof form.requestSubmit==='function'){
              try{if(submitBtn)form.requestSubmit(submitBtn);else form.requestSubmit();return true;}catch{}
            }
            if(submitBtn){submitBtn.click();return true;}
            form.dispatchEvent(new Event('submit',{bubbles:true,cancelable:true}));
          }
          return true;
        })()
    """.trimIndent()
}
