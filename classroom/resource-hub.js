import {el,button} from './plot.js'
import {filterItems,findJob,findResult,extractSearchKeywords,searchKeywordJob,searchKeywordResult,zipFiles,formatBytes} from './revision-model.js'

export const PRESET_SITE={
 id:'hitwh-space',
 name:'哈威文件空间',
 url:'https://hitwh.space/',
 preset:true
}

export const PRESET_SITES=[
 PRESET_SITE,
 {id:'qqptr-top',name:'哈威资料共享站',url:'https://www.qqptr.top/',preset:true},
 {id:'hoa-moe',name:'HITSZ 课程攻略',url:'https://hoa.moe/',preset:true},
 {id:'hitcs-github',name:'HITCS 计算机资料',url:'https://github.com/radiant-abyss/HITCS',preset:true},
 {id:'fireworks-notes',name:'薪火笔记社',url:'https://fireworks.jwyihao.top/',preset:true}
]

const STARTER_QUERIES=[
 '找线代期末冲刺和历年真题',
 '找近三年期末真题与解析',
 '找重点整理笔记和公式表'
]

const bar=(host,cls='')=>el('div',host,null,cls?'bar '+cls:'bar')

function searchInput(host,placeholder,value=''){
 const input=el('input',host,null,'hub-search')
 input.type='search'
 input.placeholder=placeholder
 input.setAttribute('aria-label',placeholder)
 input.value=value
 return input
}

function guessTag(item){
 if(item.kind==='folder')return '目录'
 if(/zip|rar|7z/i.test(item.ext||item.title))return '压缩包'
 const hit=item.title.match(/解析|答案|真题|试卷|讲义|笔记|课件|提纲|公式/)
 if(hit)return hit[0]==='试卷'?'真题':hit[0]==='答案'?'解析':hit[0]
 return item.ext?item.ext.toUpperCase().slice(0,6):'文件'
}

function tagClass(tagText){
 if(/真题|试卷/.test(tagText))return 'rh-tag rh-tag-exam'
 if(/解析|答案/.test(tagText))return 'rh-tag rh-tag-ans'
 if(/讲义|笔记|课件|提纲|公式/.test(tagText))return 'rh-tag rh-tag-note'
 if(/压缩包|ZIP/i.test(tagText))return 'rh-tag rh-tag-zip'
 if(/目录/.test(tagText))return 'rh-tag rh-tag-dir'
 return 'rh-tag'
}

function hostOf(url){
 try{return new URL(url).hostname}catch{return ''}
}

function normalizeUrl(raw){
 const trimmed=String(raw||'').trim()
 if(!trimmed)return null
 const withScheme=/^[a-z][a-z0-9+.-]*:/i.test(trimmed)?trimmed:'https://'+trimmed
 try{
  const parsed=new URL(withScheme)
  if(!/^https?:$/.test(parsed.protocol)||parsed.username||parsed.password||!parsed.hostname)return null
  return parsed.href
 }catch{return null}
}

function actionTargets(host,onGo,isZip=false){
 const row=bar(host,'rh-action-bar')
 const toLib=button(row,isZip?'导入资料库':'下载并导入资料库',()=>onGo('library'))
 toLib.className='primary'
 const toCanvas=button(row,isZip?'导入画布开写':'下载并直接开写',()=>onGo('canvas'))
 toCanvas.className='outline-btn'
 const counter=el('small',row,'','rh-counter')
 return count=>{
  toLib.disabled=toCanvas.disabled=!count
  counter.textContent=count?'已选 '+count+' 项':'请勾选文件'
 }
}

export function resourceHub({post,sheet,close,profile,busy,notice,study,refresh,reveal}){
 let sites=[...PRESET_SITES]
 let site=PRESET_SITE
 let root=null
 let page=null
 let query=''
 let siteQuery=''
 let filter=''
 let result=null
 let job=null
 let pending=''
 let timer=0
 let status=''
 let visible=false
 let aiRetryUsed=false
 let backupKeywords=[]
 const chosen=new Set()
 const downloads=new Map()
 const originals=new Map()
 const recent=new Set()

 function cancel(){
  if(job)post('stop')
  clearTimeout(timer)
  timer=0
  job=null
  pending=''
  status=''
 }

 function resetPage(){
  cancel()
  page=null
  result=null
  chosen.clear()
  filter=''
 }

 function open(){
  visible=true
  refresh()
  post('resourceListSites')
 }

 function hide(){
  visible=false
  cancel()
 }

 function leave(){
  hide()
  refresh()
 }

 function selectSite(next){
  if(!next)return
  if(next.id!==site.id){
   resetPage()
   site=next
  }
  draw()
 }

 function editSite(existing){
  const host=sheet(existing?'编辑资源站':'添加资源站')
  el('small',host,'支持高校资料站、Alist、GitHub 资料仓库或网盘分享页。')
  const name=searchInput(host,'站点名称（如 哈威文件空间 / 学院资料库）',existing?.name||'')
  name.maxLength=64
  const url=searchInput(host,'网址（如 https://hitwh.space/）',existing?.url||'')
  url.inputMode='url'
  const err=el('small',host,'','rh-err')
  const footer=bar(host,'rh-modal-bar')
  button(footer,'取消',close).className='ghost-btn'
  button(footer,'保存站点',()=>{
   const cleanName=name.value.trim()
   const href=normalizeUrl(url.value)
   if(!cleanName||!href){
    err.textContent='请填写站点名称和有效的 http/https 网址'
    return
   }
   close()
   post('resourceSaveSite',{...(existing?{id:existing.id}:{}),name:cleanName,url:href})
  }).className='primary'
  name.focus()
 }

 function runSiteSearch(term,withAi=false,isRetry=false){
  const clean=String(term||'').trim().slice(0,120)
  if(!clean){
   status='请输入课程名或关键词（如 线代、计思、高数期末），再点「搜全站」'
   draw()
   root?.querySelector('.rh-site-search-input')?.focus()
   return
  }
  cancel()
  siteQuery=clean
  filter=''
  pending=withAi?'ai':'search'
  status=isRetry
   ?'未直接命中，正在自动改用「'+clean+'」全站搜索并筛选…'
   :'正在「'+site.name+'」全站搜索「'+clean+'」…'
  draw()
  timer=setTimeout(()=>{
   pending=''
   status='全站搜索超时，可点「打开浏览」检查是否需要登录或网络状态'
   draw()
  },20000)
  post('resourceSiteSearch',{siteId:site.id,query:clean})
 }

 function requestSnapshot(withAi){
  if(withAi&&!query.trim()){
   status='先告诉 AI 你想找哪门课的什么资料，或点下方示例'
   draw()
   root?.querySelector('.rh-query')?.focus()
   return
  }
  if(withAi&&busy()){
   status='对话还在生成中，稍等片刻再筛选'
   draw()
   return
  }
  if(!withAi){
   cancel()
   pending='read'
   status='正在刷新本页目录…'
   draw()
   timer=setTimeout(()=>{
    pending=''
    status='还没读到网页目录：请先点「打开浏览」，进入课程目录后再回来刷新'
    draw()
   },14000)
   post('resourceSnapshotPage',{siteId:site.id})
   return
  }
  // Smart AI finder: search the full site first when current list doesn't yet cover the student's need!
  aiRetryUsed=false
  backupKeywords=[]
  const localTerms=extractSearchKeywords(query)
  const alreadyCovered=Boolean(
   page?.items?.length&&(
    (page.searchQuery&&localTerms.some(k=>page.searchQuery.toLowerCase().includes(k.toLowerCase())||k.toLowerCase().includes(page.searchQuery.toLowerCase())))||
    (localTerms.length&&localTerms.some(k=>filterItems(page.items,k).length>0))
   )
  )
  if(alreadyCovered){
   cancel()
   startAiFilter()
   draw()
   return
  }
  if(profile().ready){
   cancel()
   const {system,content}=searchKeywordJob(query,site.name)
   const request='kw-'+Date.now()+'-'+Math.random().toString(36).slice(2,6)
   job={request,kind:'kw',text:''}
   status='AI 正在提炼关键词，准备先搜全站再精挑…'
   draw()
   timer=setTimeout(()=>{
    const fallback=extractSearchKeywords(query)[0]||query.trim().slice(0,24)
    cancel()
    if(fallback)runSiteSearch(fallback,true)
   },25000)
   post('ask',{request,system,messages:[{role:'user',content}],textOnly:true,image:''})
   return
  }
  const kw=localTerms[0]
  if(kw){
   runSiteSearch(kw,false)
   return
  }
  cancel()
  pending='ai'
  status='正在读取当前页面目录…'
  draw()
  post('resourceSnapshotPage',{siteId:site.id})
 }

 function navigate(payload){
  resetPage()
  status='正在打开资源站页面…'
  draw()
  post('resourceNavigate',{siteId:site.id,...payload})
 }

 function startAiFilter(){
  if(!page?.items?.length){
   status='当前页没有识别到文件或目录，试试上方全站搜索或切换资源站'
   return
  }
  if(!profile().ready){
   status='尚未配置模型，已为你拉回全站结果，可直接筛选或进入下载'
   return
  }
  if(busy()){
   status='对话还在生成中，可先在右侧筛选结果'
   return
  }
  const {system,content}=findJob(page,query)
  const request='find-'+Date.now()+'-'+Math.random().toString(36).slice(2,6)
  job={request,kind:'find',text:''}
  status='AI 正在阅读搜索结果并挑出最值得下载的资料…'
  timer=setTimeout(()=>{
   cancel()
   status='响应超时，已保留全站结果列表，可直接筛选或进入下载'
   draw()
  },95000)
  post('ask',{request,system,messages:[{role:'user',content}],textOnly:true,image:''})
 }

 function openZipModal(d){
  const host=sheet('ZIP 资料包清单')
  const head=bar(host,'rh-zip-head')
  el('b',head,d.filename||'压缩包')
  const files=zipFiles(d.zipEntries)
  const supported=files.filter(x=>x.supported)
  const selected=new Set(supported.map(x=>x.entryPath))
  el('small',host,supported.length
   ?'已自动预勾选可解析的 PDF / 图片 / 文档，并隐藏系统缓存文件。'
   :'这个压缩包里暂未找到可直接解析的资料格式。')

  const tools=bar(host,'rh-zip-tools')
  const list=el('div',host,null,'rh-zip-list')
  const actionHost=el('div',host,null,'rh-zip-actions')
  const updateCount=actionTargets(actionHost,target=>{
   close()
   post('resourceImportZipEntries',{downloadId:d.id,entries:[...selected],target})
  },true)

  const boxes=[]
  const sync=()=>{
   boxes.forEach(({cb,entryPath})=>{cb.checked=selected.has(entryPath)})
   updateCount(selected.size)
  }
  if(supported.length){
   button(tools,'全选可用 ('+supported.length+')',()=>{
    supported.forEach(x=>selected.add(x.entryPath))
    sync()
   }).className='ghost-btn'
   button(tools,'清空',()=>{
    selected.clear()
    sync()
   }).className='ghost-btn'
  }

  for(const x of files){
   const row=el('label',list,null,'rh-row'+(x.supported?'':' is-disabled'))
   const cb=el('input',row)
   cb.type='checkbox'
   cb.checked=!!x.supported
   cb.disabled=!x.supported
   cb.onchange=()=>{
    if(cb.checked)selected.add(x.entryPath)
    else selected.delete(x.entryPath)
    updateCount(selected.size)
   }
   boxes.push({cb,entryPath:x.entryPath})
   const info=el('div',row,null,'rh-row-body')
   const titleLine=el('div',info,null,'rh-row-title')
   const t=x.ext?x.ext.toUpperCase().slice(0,6):'文件'
   el('span',titleLine,t,tagClass(t))
   el('b',titleLine,x.name||x.entryPath)
   const meta=[x.entryPath!==x.name?x.entryPath:'',formatBytes(x.size),!x.supported?'暂不支持该格式':''].filter(Boolean).join(' · ')
   if(meta)el('small',info,meta)
  }
  updateCount(selected.size)
 }

 function renderDownloads(){
  const list=root?.querySelector('.rh-downloads')
  if(!list)return
  list.replaceChildren()
  const all=[...downloads.values()].reverse()
  if(!all.length)return
  el('div',list,'传输与导入状态','rh-section-label')
  for(const d of all){
   const card=el('div',list,null,'rh-file is-'+(d.status||'ready'))
   const top=bar(card,'rh-file-top')
   el('b',top,d.filename||'资料文件')
   const stateMap={
    downloading:'下载中 '+(d.progress||0)+'%',
    ready:'已下载，正在整理…',
    imported:'已导入',
    error:'未完成',
    zip_preview:'ZIP 待挑选'
   }
   el('span',top,stateMap[d.status]||'',`rh-state rh-state-${d.status||'ready'}`)
   if(d.error||d.message)el('small',card,d.error||d.message)
   if(d.status==='downloading'){
    const prog=el('progress',card)
    prog.max=100
    prog.value=Math.max(0,Math.min(100,Number(d.progress)||0))
    const cRow=bar(card)
    button(cRow,'取消下载',()=>post('resourceCancelDownload')).className='ghost-btn'
   }
   if(d.status==='zip_preview'){
    const row=bar(card)
    button(row,'挑选包内文件',()=>openZipModal(d)).className='primary'
   }
   if(d.status!=='imported')continue
   const actions=bar(card)
   if(d.noteId){
    button(actions,'打开手写',()=>post('openNote',{id:d.noteId,docId:d.docId||'',name:d.filename||''})).className=d.docId?'outline-btn':'primary'
   }else if(d.siteId){
    const orig=originals.get(d.siteId+'\n'+d.filename)
    if(orig){
     button(actions,'打开手写',()=>post('resourceDownloadItems',{siteId:d.siteId,items:[orig],target:'canvas'})).className='ghost-btn'
    }
   }
   if(d.docId){
    button(actions,'用它组真题卷',()=>study(d.docId,true)).className='primary'
    button(actions,'去 Studio 复习',()=>study(d.docId,false)).className='outline-btn'
   }
  }
 }

 function renderDirectory(host){
  const picks=result?.picks||new Map()
  const order=[...picks.keys()]
  const sorted=page.items.slice().sort((a,b)=>{
   const ia=order.indexOf(a.idx),ib=order.indexOf(b.idx)
   return (ia<0?Infinity:ia)-(ib<0?Infinity:ib)
  })

  const head=bar(host,'rh-dir-head')
  const crumb=[...(page.breadcrumbs||[]),page.title].filter(Boolean).join(' / ')||site.name
  el('b',head,crumb)
  if(page.searchQuery)el('span',head,'全站搜「'+page.searchQuery+'」','rh-search-badge')
  el('small',head,'共 '+page.items.length+' 项'+(page.truncated?'（仅显示前段）':''))

  const hasDirect=sorted.some(x=>x.downloadable!==false&&x.kind!=='folder')
  const localFilter=searchInput(host,'筛当前列表（支持标题、标签或格式）…',filter)
  localFilter.classList.add('rh-local-filter')
  const updateTargets=hasDirect
   ?actionTargets(host,target=>{
    const items=sorted.filter(x=>chosen.has(x.idx)).map(({idx,href,title})=>({idx,href:href||'',title}))
    if(!items.length)return
    for(const item of items)originals.set(site.id+'\n'+item.title,item)
    chosen.clear()
    paint()
    post('resourceDownloadItems',{siteId:site.id,items,target})
   })
   :null
  const list=el('div',host,null,'rh-list')

  function paint(){
   list.replaceChildren()
   updateTargets?.(chosen.size)
   const matches=filterItems(sorted,filter)
   if(!matches.length){
    const box=el('div',list,null,'rh-empty-inline')
    if(filter.trim()){
     el('span',box,'当前列表没有匹配「'+filter.trim()+'」的资料。')
     button(box,'去「'+site.name+'」全站搜索「'+filter.trim()+'」',()=>runSiteSearch(filter.trim(),false)).className='primary'
    }else if(page.loginRequired){
     el('span',box,'当前站点需要登录后才能查看全部资料。')
     button(box,'打开浏览并登录',()=>post('resourceOpenSite',{siteId:site.id})).className='primary'
    }else{
     el('span',box,page.searchQuery?'全站未找到与「'+page.searchQuery+'」匹配的资料，换个更短的关键词试试。':'本页暂未识别到资料文件，可点上方「搜全站」或「打开浏览」。')
    }
    return
   }
   let section=''
   for(const item of matches){
    const pick=picks.get(item.idx)
    const nextSection=pick?'AI 优先推荐':picks.size?'当前结果其他资料':page.searchQuery?'全站搜索结果':'当前目录内容'
    if(nextSection!==section){
     section=nextSection
     el('div',list,section,'rh-group'+(pick?' is-picked':''))
    }
    const canDownload=item.downloadable!==false&&item.kind!=='folder'
    const isSpaFile=!canDownload&&item.kind==='file'
    const row=el(canDownload?'label':'div',list,null,'rh-row'+(pick?' is-picked':''))
    if(canDownload){
     const cb=el('input',row)
     cb.type='checkbox'
     cb.checked=chosen.has(item.idx)
     cb.onchange=()=>{
      if(cb.checked)chosen.add(item.idx)
      else chosen.delete(item.idx)
      updateTargets?.(chosen.size)
     }
    }else{
     el('span',row,item.kind==='folder'?'📁':isSpaFile?'📄':'🔗','rh-row-icon')
    }
    const body=el('div',row,null,'rh-row-body')
    const titleLine=el('div',body,null,'rh-row-title')
    const tagText=pick?.tag||guessTag(item)
    el('span',titleLine,tagText,tagClass(tagText))
    if(item.ext&&tagText.toUpperCase()!==item.ext.toUpperCase()){
     el('span',titleLine,item.ext.toUpperCase().slice(0,6),'rh-tag')
    }
    el('b',titleLine,item.title)
    if(pick?.reason)el('div',body,pick.reason,'rh-reason')
    const meta=[item.sizeText,item.meta].filter(Boolean).join(' · ')
    if(meta)el('small',body,meta)
    if(Array.isArray(item.tags)&&item.tags.length){
     const tagWrap=el('div',body,null,'rh-item-tags')
     for(const t of item.tags.slice(0,6))el('span',tagWrap,t,'rh-item-tag')
    }
    if(!canDownload){
     const btnLabel=item.kind==='folder'?'进入该目录 →':isSpaFile?'进入下载':'打开页面'
     const btn=button(row,btnLabel,()=>navigate({itemIdx:item.idx,href:item.href||''}))
     btn.className=isSpaFile?'rh-detail-btn':'outline-btn rh-enter-btn'
    }
   }
  }

  localFilter.oninput=()=>{
   filter=localFilter.value
   paint()
  }
  localFilter.onkeydown=e=>{
   if(e.key==='Enter'&&filter.trim()){
    e.preventDefault()
    runSiteSearch(filter.trim(),false)
   }
  }
  paint()
 }

 function draw(){
  if(!visible||!root?.isConnected)return
  root.replaceChildren()

  const top=bar(root,'rh-top')
  el('h3',top,'资源站')
  const domain=hostOf(site.url)
  if(domain)el('span',top,domain,'rh-domain')

  const siteStrip=bar(root,'rh-sites')
  for(const s of sites){
   const chip=button(siteStrip,s.name,()=>selectSite(s))
   chip.className='rh-chip'
   chip.setAttribute('aria-pressed',String(s.id===site.id))
  }
  button(siteStrip,'＋ 添加资源站',()=>editSite()).className='ghost-btn rh-add-site'

  const siteActions=bar(root,'rh-site-actions')
  button(siteActions,'打开浏览',()=>{
   resetPage()
   status='正在打开「'+site.name+'」，登录或进入课程目录后可随时回来筛选'
   draw()
   post('resourceOpenSite',{siteId:site.id})
  }).className='primary'
  button(siteActions,'刷新本页目录',()=>requestSnapshot(false)).className='outline-btn'
  const manage=el('details',siteActions,null,'rh-manage')
  el('summary',manage,'管理')
  const manageBar=bar(manage,'rh-manage-bar')
  button(manageBar,'清除登录态',()=>{
   resetPage()
   status='已请求清除「'+site.name+'」登录态'
   draw()
   post('resourceClearSiteSession',{siteId:site.id})
  }).className='ghost-btn'
  if(!site.preset){
   button(manageBar,'编辑站点',()=>editSite(site)).className='ghost-btn'
   button(manageBar,'删除站点',e=>{
    if(e.target.textContent==='确认删除'){
     resetPage()
     post('resourceDeleteSite',{id:site.id})
    }else e.target.textContent='确认删除'
   }).className='ghost-btn rh-danger'
  }

  const layout=el('div',root,null,'rh-layout')
  const panel=el('section',layout,null,'rh-panel')
  el('b',panel,'AI 帮找资料')
  const queryBox=searchInput(panel,'想找哪门课的什么资料？',query)
  queryBox.classList.add('rh-query')
  queryBox.maxLength=400
  queryBox.oninput=()=>{query=queryBox.value}
  queryBox.onkeydown=e=>{if(e.key==='Enter'){e.preventDefault();requestSnapshot(true)}}

  const starters=bar(panel,'rh-starters')
  for(const text of STARTER_QUERIES){
   button(starters,text,()=>{
    query=queryBox.value=text
    queryBox.focus()
   }).className='rh-starter'
  }

  const runRow=bar(panel,'rh-run-row')
  button(runRow,'帮我筛选',()=>requestSnapshot(true)).className='primary'
  if(job||pending)button(runRow,'停止',()=>{cancel();draw()}).className='ghost-btn'
  if(!profile().ready)button(runRow,'配置模型',()=>post('settings')).className='outline-btn'

  if(status)el('div',panel,status,'rh-status')
  if(result?.advice){
   const box=el('div',panel,null,'rh-advice')
   el('p',box,result.advice)
  }

  const showSearch=Boolean(result?.search?.length||(result&&!result.picks.size)||page?.searchHint)
  if(showSearch){
   const sBox=el('div',panel,null,'rh-search-tips')
   el('small',sBox,result&&!result.picks.size?'当前结果暂未命中，点下面推荐词直接搜全站：':'全站搜索推荐词：')
   const words=result?.search?.length
    ?result.search
    :[extractSearchKeywords(query)[0]||'期末真题','历年试卷','答案解析']
   const chipRow=bar(sBox)
   for(const word of [...new Set(words)].slice(0,3)){
    button(chipRow,'🔍 '+word,()=>runSiteSearch(word,false)).className='rh-chip'
   }
  }

  const main=el('section',layout,null,'rh-main')
  el('div',main,null,'rh-downloads')
  renderDownloads()

  // Primary Full-Site Search Bar (always visible right at the top!)
  const siteSearchRow=bar(main,'rh-site-search')
  const siteSearchInput=searchInput(siteSearchRow,'在「'+site.name+'」全站搜索（如 线代、高数期末）…',siteQuery)
  siteSearchInput.classList.add('rh-site-search-input')
  siteSearchInput.oninput=()=>{siteQuery=siteSearchInput.value}
  siteSearchInput.onkeydown=e=>{
   if(e.key==='Enter'){
    e.preventDefault()
    runSiteSearch(siteSearchInput.value,false)
   }
  }
  button(siteSearchRow,'搜全站',()=>runSiteSearch(siteSearchInput.value,false)).className='primary'

  if(page){
   renderDirectory(main)
  }else{
   const empty=el('div',main,null,'rh-empty')
   el('b',empty,'从「'+site.name+'」直接搜全站真题与讲义')
   el('p',empty,'上方直接输入课程名按「搜全站」驱动站内搜索，或在左侧告诉 AI 你想找的资料，将自动先搜全站再精挑。也可点「打开浏览」直接登录翻阅。')
  }
 }

 function receive(d){
  if(job&&d.request===job.request&&(d.type==='delta'||d.type==='end')){
   if(d.type==='delta'){
    job.text+=d.text||''
    return true
   }
   const doneJob=job
   clearTimeout(timer)
   timer=0
   job=null
   if(doneJob.kind==='kw'){
    const kws=searchKeywordResult(doneJob.text,query)
    const primary=kws[0]||extractSearchKeywords(query)[0]||query.trim().slice(0,24)
    backupKeywords=kws.slice(1).filter(k=>k&&k.toLowerCase()!==primary.toLowerCase())
    if(primary){
     runSiteSearch(primary,true)
    }else{
     pending='ai'
     post('resourceSnapshotPage',{siteId:site.id})
     draw()
    }
    return true
   }
   result=findResult(doneJob.text,page?.items||[])
   // Auto follow-up search (at most 1 round) when first AI search had 0 picks and AI or backup keywords suggest a better term!
   if(!d.error&&!result.picks.size&&!aiRetryUsed){
    const tried=(page?.searchQuery||siteQuery||'').trim().toLowerCase()
    const nextKw=[...(result.search||[]),...backupKeywords]
     .map(x=>String(x||'').trim())
     .find(x=>x&&x.toLowerCase()!==tried)
    if(nextKw){
     aiRetryUsed=true
     runSiteSearch(nextKw,true,true)
     return true
    }
   }
   if(d.error&&!result.picks.size&&!result.advice){
    status='筛选未完成，可以先在右侧筛选或重搜全站'
   }else if(d.error){
    status='结果可能未完全收完，已保留收到的推荐'
   }else if(result.picks.size){
    status='已为你挑出 '+result.picks.size+' 项优先资料'+(page?.items?.some(x=>x.downloadable!==false&&x.kind!=='folder'&&result.picks.has(x.idx))?'，可直下文件已自动勾选':'，点右侧「进入下载」直达详情页')
   }else if(result.search?.length){
    status='当前结果未直接命中，试试下方全站搜索推荐词：'
   }else if(result.advice){
    status='当前结果未直接命中，可换个课程全称搜全站或切换其他资料库'
   }else{
    status='当前结果未发现直接匹配的文件，可试下方推荐词搜全站或切换站点'
   }
   chosen.clear()
   for(const x of page?.items||[]){
    if(x.downloadable!==false&&x.kind!=='folder'&&result.picks.has(x.idx))chosen.add(x.idx)
   }
   draw()
   return true
  }

  if(d.type==='resourceSites'){
   sites=Array.isArray(d.sites)&&d.sites.length?d.sites:[...PRESET_SITES]
   const target=sites.find(s=>s.id===d.activeSiteId)||sites.find(s=>s.id===site.id)||sites[0]
   selectSite(target)
   return true
  }

  if(d.type==='resourceSearchState'){
   if(d.siteId&&d.siteId!==site.id)return true
   if(d.status==='need_login'||d.status==='error'||d.status==='unresponsive'){
    cancel()
    status=d.message||(d.status==='need_login'
     ?'此资源站需先登录才能搜索全部资料，已为你打开页面'
     :d.status==='unresponsive'
      ?'网页未响应本次站内搜索，可点「打开浏览」直接在该页搜索'
      :'站内搜索未完成，请点「打开浏览」重试')
    draw()
    return true
   }
   if(d.status==='no_search_box'){
    if(!job&&!pending){
     status=d.message||'当前页面未提供站内搜索框，已刷新本页目录'
     draw()
    }
    return true
   }
   if(d.status==='done'){
    if(!job&&!pending&&!status){
     status=d.count?'全站搜到 '+d.count+' 项「'+(d.query||siteQuery)+'」相关资料':'全站未搜到「'+(d.query||siteQuery)+'」相关结果，可换个短词'
     draw()
    }
    return true
   }
   return true
  }

  if(d.type==='resourcePageSnapshot'){
   if(d.siteId&&d.siteId!==site.id){
    const matched=sites.find(s=>s.id===d.siteId)
    if(matched)site=matched
    else if(pending)return true
   }
   const shouldAi=pending==='ai'
   const wasSearch=pending==='search'
   resetPage()
   page={
    ...d,
    items:(d.items||[]).filter(x=>x&&typeof x.title==='string'&&x.title.trim()&&Number.isInteger(x.idx))
   }
   if(page.searchQuery)siteQuery=page.searchQuery
   if(!visible){
    visible=true
    reveal?.()
   }
   if(shouldAi){
    if(!page.items.length&&!aiRetryUsed){
     const tried=(page.searchQuery||siteQuery||'').trim().toLowerCase()
     const nextKw=backupKeywords.find(x=>x&&x.toLowerCase()!==tried)
     if(nextKw){
      aiRetryUsed=true
      runSiteSearch(nextKw,true,true)
      return true
     }
    }
    startAiFilter()
   }
   else if(wasSearch){
    status=page.items.length
     ?'全站搜到 '+page.items.length+' 项'+(page.searchQuery?'「'+page.searchQuery+'」':'')+'相关资料'
     :'全站暂未搜到匹配结果，可换个更短的关键词或切换其他资料库'
   }
   draw()
   return true
  }

  if(d.type==='resourceDownloadState'){
   const id=d.downloadId||('dl-'+Date.now())
   const merged={
    ...downloads.get(id),
    id,
    siteId:d.siteId||site.id,
    filename:d.filename||downloads.get(id)?.filename||'资料文件',
    mime:d.mime||'',
    status:d.status||'ready',
    progress:d.progress??0,
    localPath:d.localPath||'',
    docId:d.docId||downloads.get(id)?.docId||'',
    noteId:d.noteId||downloads.get(id)?.noteId||'',
    zipEntries:d.zipEntries||downloads.get(id)?.zipEntries||[],
    message:d.message||'',
    error:d.error||''
   }
   downloads.set(id,merged)
   if(merged.status==='imported'&&merged.docId){
    recent.add(merged.docId)
    post('sources')
   }
   renderDownloads()
   if(merged.status==='zip_preview'&&!document.querySelector('dialog[open]')){
    openZipModal(merged)
   }
   if(!visible&&merged.status==='imported'){
    notice(merged.noteId&&merged.docId
     ? merged.filename+' 已加入主界面笔记与资料库'
     : merged.filename+' 已导入，可去 Studio 组真题仿真卷')
   }
   return true
  }

  return false
 }

 return {
  open,
  hide,
  receive,
  recent,
  get active(){return visible},
  get asking(){return !!job},
  get currentSite(){return site},
  mount(host){
   root=host
   host.classList.add('rh')
   draw()
  }
 }
}
