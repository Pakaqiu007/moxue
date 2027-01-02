import {el,button} from './plot.js'
import {locator} from './studio.js'
import {validate} from './protocol.js'
import {prepare,parseResult,tools,languages,sizes,levels,scopeFor,redo,revision,isWeakCard,isMissedQuiz} from './studio-model.js'

const uid=()=>crypto.randomUUID?.()||Date.now().toString(36)+Math.random().toString(36).slice(2)
const bar=(host,cls='')=>el('div',host,null,cls&&!cls.startsWith('bar ')?'bar '+cls:(cls||'bar'))
function act(host,text,fn,cls='outline-btn'){
 const b=button(host,text,fn);b.className=cls;return b
}
function pick(host,label,values,value){
 const row=el('label',host,label,'sm-field'),s=el('select',row)
 s.setAttribute('aria-label',label)
 for(const v of values)el('option',s,v).value=v
 s.value=value
 return s
}
function figure(host,labels){
 if(!labels)return
 const c=el('canvas',host,null,'sm-figure')
 c.width=620;c.height=labels.length*105
 c.setAttribute('role','img');c.setAttribute('aria-label',labels.join('，'))
 const g=c.getContext('2d')
 g.font='500 26px sans-serif';g.textAlign='center';g.textBaseline='middle'
 labels.forEach((text,i)=>{
  const y=i*105+52
  g.fillStyle=i%2?'#ddf4ed':'#e7eefc'
  g.fillRect(40,y-33,540,66)
  g.fillStyle='#17344e';g.fillText(text,310,y,514)
  if(i){g.strokeStyle='#37857c';g.lineWidth=3;g.beginPath();g.moveTo(310,y-72);g.lineTo(310,y-33);g.stroke()}
 })
}
// Project a private tree into the existing offline, allowlisted widget format.
function exportTree(r){
 const branches=[]
 const collect=(parentId,prefix='')=>{
  const out=[]
  r.items.forEach((y,j)=>{
   if(y.parent!==parentId)return
   const label=prefix?prefix+' · '+y.q:y.q
   out.push(label)
   out.push(...collect(j+1,y.q))
  })
  return out
 }
 r.items.forEach((x,i)=>{
  if(x.parent)return
  const sub=collect(i+1)
  if(!sub.length)sub.push((x.why||x.q).slice(0,100))
  for(let n=0;n<sub.length;n+=6)branches.push({title:x.q.slice(0,48),items:sub.slice(n,n+6).map(t=>t.slice(0,100))})
 })
 return validate({renderer:'mindmap',title:'思维导图',root:r.title.slice(0,60),branches})
}
function summarizeHistory(r){
 if(r.draft)return '草稿 · 待生成'
 if(r.reference&&!r.items.length)return '参考稿'
 const s=r.state||{}
 if(r.kind==='quiz'){
  const answered=Object.keys(s.answers||{}).length
  const right=r.items.filter((x,i)=>x.answer!=null&&s.answers?.[i]===x.answer).length
  return answered?'已答 '+answered+'/'+r.count+' · 对 '+right:r.count+' 题'
 }
 if(r.kind==='cards'){
  const known=r.items.filter((_,i)=>s.mastery?.[i]==='known').length
  const weak=r.items.filter((_,i)=>isWeakCard(s.mastery||{},i)).length
  if(known||weak)return '会 '+known+(weak?' · 待巩固 '+weak:'')+' / '+r.count+' 张'
  return r.count+' 张'
 }
 return r.count+' 节点'
}
function formatChars(n){return n>=1000?(n/1000).toFixed(1)+'k 字':n+' 字'}

export function modelStudio({post,profile,ids,docs,request,quietRequest,collectQuiz,current,sheet,close,rerender,isOpen,notice,renderInlineMath:math}){
 let records=[],loaded=false,listTicket='',busy=null,failure=null,openId='',storageError='',retryWrite=null
 const writes=new Map()
 // In-memory passage cache for inline quote previews; never persisted into records.
 const passageCache=new Map()
 const refresh=()=>{if(isOpen())rerender()}
 function load(){
  if(loaded||listTicket)return
  listTicket=uid();post('studioList',{ticket:listTicket})
 }
 function write(record,remove=false){
  const ticket=uid()
  writes.set(ticket,{record,remove})
  if(!remove)records=[record,...records.filter(r=>r.id!==record.id)]
  post(remove?'studioRemove':'studioPut',{ticket,id:record.id,...(remove?{}:{record})})
 }
 function readCachedPassage(ref,done){
  const ck=ref.docId+'\0'+ref.location+'\0'+(ref.pageId||'')
  if(passageCache.has(ck)){done(passageCache.get(ck));return}
  if(!quietRequest){done(null);return}
  const known=docs?.()||[]
  if(known.length&&!known.some(d=>d.id===ref.docId)){done(null);return}
  quietRequest('readPassage',locator(ref),rows=>{
   const row=rows?.[0]||null
   if(row)passageCache.set(ck,row)
   done(row)
  })
 }
 function openPassageDialog(ref,a){
  request('readPassage',locator(ref),([row])=>{
   const body=sheet(ref.name+' · '+ref.location)
   if(!row||(row.pageId||'')!==(ref.pageId||'')||row.docId!==ref.docId||row.location!==ref.location||revision(row.text)!==ref.revision){
    el('p',body,'原文已变化，无法核实旧依据。请更新资料后重新生成。');return
   }
   passageCache.set(ref.docId+'\0'+ref.location+'\0'+(ref.pageId||''),row)
   const p=el('p',body,null,'original')
   p.append(row.text.slice(0,a.at));el('mark',p,row.text.slice(a.at,a.at+a.length));p.append(row.text.slice(a.at+a.length))
   p.querySelector('mark').scrollIntoView({block:'center'})
   if(row.kind==='note'&&row.pageId)act(body,'跳到笔记这一页',()=>{close();post('jumpPassage',{...locator(row),ticket:'jump'})},'primary')
  })
 }
 function renderInlineQuotes(container,r,x){
  container.replaceChildren()
  if(!x.refs?.length)return
  const list=el('div',container,null,'sm-quotes')
  for(const a of x.refs){
   const ref=r.refs[a.index]
   if(!ref)continue
   const card=el('div',list,null,'sm-quote-card')
   const head=bar(card,'sm-quote-head')
   el('span',head,ref.name+' · '+ref.location,'sm-quote-loc')
   const toolsBar=el('span',head,null,'sm-quote-acts')
   act(toolsBar,'看整段',()=>openPassageDialog(ref,a),'sm-link-btn')
   if(ref.kind==='note'&&ref.pageId){
    act(toolsBar,'跳到笔记',()=>post('jumpPassage',{...locator(ref),ticket:'jump'}),'sm-link-btn')
   }
   const snippet=el('p',card,'正在定位原文…','sm-quote-text')
   readCachedPassage(ref,row=>{
    if(!snippet.isConnected)return
    if(!row||(row.pageId||'')!==(ref.pageId||'')||row.docId!==ref.docId||row.location!==ref.location||revision(row.text)!==ref.revision){
     snippet.textContent='原资料已更新，点「看整段」或重新生成核对。'
     snippet.classList.add('muted')
     return
    }
    const before=Math.max(0,a.at-38),after=Math.min(row.text.length,a.at+a.length+48)
    snippet.replaceChildren()
    if(before>0)snippet.append('…')
    snippet.append(row.text.slice(before,a.at))
    el('mark',snippet,row.text.slice(a.at,a.at+a.length))
    snippet.append(row.text.slice(a.at+a.length,after))
    if(after<row.text.length)snippet.append('…')
   })
  }
 }
 function configure(kind,topic='',draft,scope='overview',seed=null){
  if(busy)return
  const allowed=[...ids()]
  if(draft&&!draft.refs.every(r=>allowed.includes(r.docId))){
   const b=sheet('需要重新勾选来源')
   el('p',b,'请在「来源」重新勾选以下资料，再核对当前片段。')
   for(const name of new Set(draft.refs.map(r=>r.name)))el('b',b,name)
   return
  }
  el('p',sheet('核对复习范围'),'正在本机读取资料片段…')
  const display=(rows,meta={})=>{
   const host=sheet('生成'+tools[kind])
   if(!rows.length){
    el('p',host,topic?'没有找到与「'+topic+'」匹配的片段，可以换个关键词或看全篇概览。':'没有可读取的片段，请先在「来源」确认资料包含文字。')
    const emptyBar=bar(host)
    act(emptyBar,'全篇概览',()=>configure(kind,'',undefined,'overview',seed),'primary')
    act(emptyBar,'自选章节',()=>configure(kind,'',undefined,'all',seed))
    return
   }
   const form=el('div',host,null,'sm-form')
   const fields=el('div',form,null,'sm-fields')
   const defaultCount=draft?.count??seed?.count??(kind==='map'?8:5)
   const count=pick(fields,kind==='map'?'节点数':'数量',sizes,defaultCount)
   const level=pick(fields,'难度',levels,draft?.level??seed?.level??'进阶')
   const language=pick(fields,'语言',languages,draft?.language??seed?.language??languages[0])
   const fig=el('label',fields,'配图','sm-field'),picture=el('input',fig)
   picture.type='checkbox';picture.checked=!!(draft?.picture??seed?.picture)
   const focus=el('textarea',form);focus.placeholder='复习重点（选填，例如：重点考概念对比、公式适用条件）'
   focus.maxLength=400;focus.rows=2;focus.value=draft?.focus??seed?.focus??topic

   const currentSeed=()=>({count:+count.value,level:level.value,language:language.value,picture:picture.checked,focus:focus.value})
   const total=meta.total||rows.length
   const scopeBox=el('div',form,null,'sm-scope-box')
   const scopeHead=bar(scopeBox,'sm-scope-head')
   const summaryTitle=el('b',scopeHead,'')
   const charBadge=el('small',scopeHead,'','sm-char-badge')
   const coverageLine=el('div',scopeBox,null,'sm-coverage-chips')
   const uncovHint=el('small',scopeBox,'','sm-uncov-hint')

   if(!draft){
    const scopeBar=bar(scopeBox,'sm-scope-pills')
    const scopeOpts=[['overview','全篇概览'],['start','前半部分'],['middle','中段'],['end','后半部分'],['all','自选章节']]
    for(const [k,name] of scopeOpts){
     act(scopeBar,name,()=>configure(kind,'',undefined,k,currentSeed()),scope===k&&!topic?'primary':'outline-btn')
    }
    const kwRow=bar(scopeBox,'sm-kw-row')
    const kwInput=el('input',kwRow,null,'hub-search')
    kwInput.type='search'
    kwInput.value=topic
    kwInput.placeholder=scope==='all'?'筛选下方章节或输入关键词检索':'按章节或关键词聚焦，如：微积分 / 第三章'
    const runKw=()=>{
     const q=kwInput.value.trim()
     configure(kind,q,undefined,q?'overview':scope,currentSeed())
    }
    kwInput.onkeydown=e=>{if(e.key==='Enter'){e.preventDefault();runKw()}}
    act(kwRow,'聚焦查找',runKw,'outline-btn')
    if(topic)act(kwRow,'清除',()=>configure(kind,'',undefined,'overview',currentSeed()),'ghost-btn')
    if(scope==='all'){
     kwInput.oninput=()=>{
      const q=kwInput.value.trim().toLowerCase()
      rowEls.forEach(({box,r})=>{
       box.hidden=!!q&&!(r.name+' '+r.location+' '+r.text).toLowerCase().includes(q)
      })
     }
    }
   }

   const pickTools=bar(scopeBox,'sm-pick-tools')
   const listWrap=el('div',form,null,'sm-passage-list')
   const defaultPick=rows.length<=12?new Set(rows.map((_,i)=>i)):new Set(Array.from({length:8},(_,k)=>Math.round(k*(rows.length-1)/7)))
   const rowEls=rows.map((r,idx)=>{
    const box=el('div',listWrap,null,'source excerpt-row sm-passage-item')
    const label=el('label',box),cb=el('input',label)
    cb.type='checkbox';cb.checked=defaultPick.has(idx)
    el('span',label,r.location,'sm-loc-tag')
    el('b',label,r.name)
    const det=el('details',box)
    const previewText=r.text.replace(/\s+/g,' ').trim()
    el('summary',det,previewText.slice(0,68)+(previewText.length>68?'…':''))
    el('p',det,r.text,'original')
    return {box,cb,r}
   })
   const checks=rowEls.map(x=>x.cb)
   act(pickTools,'全选（最多12段）',()=>{
    let n=0
    rowEls.forEach(({box,cb})=>{if(!box.hidden&&n<12){cb.checked=true;n++}else cb.checked=false})
    update()
   },'ghost-btn')
   if(rows.length>12){
    act(pickTools,'均匀选 8 段',()=>{
     const vis=rowEls.filter(x=>!x.box.hidden)
     rowEls.forEach(x=>{x.cb.checked=false})
     const take=Math.min(8,vis.length)
     for(let k=0;k<take;k++)vis[Math.round(k*(vis.length-1)/Math.max(1,take-1))].cb.checked=true
     update()
    },'ghost-btn')
   }
   act(pickTools,'清空',()=>{checks.forEach(c=>{c.checked=false});update()},'ghost-btn')

   const model=profile().model
   const msg=el('div',form,'','feedback'),actions=bar(host.closest('dialog'))
   const consent=el('small',actions,null,'sm-consent')
   function selected(){return rows.filter((_,i)=>checks[i].checked)}
   function update(){
    const a=selected()
    const docCount=new Set(a.map(x=>x.docId)).size
    const chars=a.reduce((n,x)=>n+x.text.length,0)
    summaryTitle.textContent='已选 '+a.length+' / '+total+' 段'+(a.length>12?'（超出 12 段上限）':'')
    charBadge.textContent=formatChars(chars)+(chars>20000?' · 接近上限':'')
    charBadge.classList.toggle('warn',chars>20000||a.length>12)
    coverageLine.replaceChildren()
    const locs=[...new Set(a.map(r=>r.location))]
    if(locs.length){
     locs.slice(0,8).forEach(loc=>el('span',coverageLine,loc,'sm-cov-pill'))
     if(locs.length>8)el('span',coverageLine,'+'+(locs.length-8)+' 处','sm-cov-pill muted')
    }else{
     el('small',coverageLine,'尚未勾选片段')
    }
    const missed=Math.max(0,total-a.length)
    uncovHint.textContent=draft?'已按上次范围恢复':missed>0?'还有 '+missed+' 段未选，可切换上方范围或展开微调':'已覆盖全部资料段落'
    consent.textContent='将发送已选 '+docCount+' 份资料、'+a.length+' 段原文给 '+(model||'当前模型')
   }
   checks.forEach(c=>c.onchange=update);update()
   function submit(later){
    try{
     const chosen=selected()
     const opts={kind,count:+count.value,level:level.value,picture:picture.checked,language:language.value,focus:focus.value}
     const job=prepare(opts,chosen,ids())
     const refs=chosen.map(locator),time=Date.now()
     if(later){
      write({...opts,refs,version:1,draft:true,id:draft?.id||uid(),time,title:opts.focus||'待生成'+tools[kind]})
      close();refresh();return
     }
     if(!profile().ready)throw Error('模型未配置，请先设置 API 密钥，再重新核对。')
     if(profile().model!==model)throw Error('模型已切换，请重新打开并核对。')
     if(busy)return
     const ticket=uid()
     busy={ticket,job,session:current(),page:current().page,opts,refs,model,draftId:draft?.id,origin:openId}
     failure=null;close();refresh()
     post('studioGenerate',{ticket,model,refs,system:job.system,content:job.content})
    }catch(e){msg.textContent=e.message;msg.scrollIntoView({block:'nearest'})}
   }
   act(actions,'稍后生成',()=>submit(true))
   if(!profile().ready)act(actions,'配置模型',()=>{close();post('settings')})
   act(actions,'立即生成',()=>submit(false),'primary')
  }
  if(draft)request('restorePassages',{refs:draft.refs},display)
  else request('retrieve',{ids:allowed,query:topic,overview:!topic,scope,maxItems:scope==='all'?48:scope==='overview'?8:12},display)
 }
 function fail(task,text){
  failure={text,session:task.session,opts:{...task.opts,refs:task.refs,id:task.draftId}}
  busy=null;refresh()
 }
 function receive(d){
  if(d.type==='studioList'&&listTicket&&d.ticket===listTicket){
   loaded=true;listTicket=''
   records=d.records.filter(r=>r?.version===1&&Object.hasOwn(tools,r.kind)&&Array.isArray(r.refs)&&(r.draft||Array.isArray(r.items)&&(r.items.length||r.reference)&&r.state))
   storageError='';refresh()
  }
  if(d.type==='studioStorageError'||d.type==='studioSaved'){
   if(d.ticket===listTicket&&listTicket){listTicket='';loaded=true;storageError='无法读取本机历史，请重试';refresh();return}
   const w=writes.get(d.ticket);if(!w)return
   writes.delete(d.ticket)
   if(d.type==='studioStorageError'){
    storageError='保存失败，请检查本机空间。关闭前请重试。';retryWrite=w;refresh()
   }else if(w.remove){
    records=records.filter(r=>r.id!==w.record.id)
    if(openId===w.record.id)openId=''
    refresh()
   }
  }
  if(d.type==='studioResult'&&busy&&d.ticket===busy.ticket){
   const task=busy
   if(d.stale||current()!==task.session||current().page!==task.page){busy=null;refresh();return}
   if(d.error&&!d.result?.trim()){fail(task,d.error);return}
   try{
    const rec={...parseResult(d.result,task.job,d.incomplete||!!d.error),focus:task.opts.focus,time:Date.now(),id:task.draftId||uid(),model:task.model}
    busy=null;failure=null;write(rec)
    if(current()===task.session&&isOpen()&&openId===task.origin)openId=rec.id
    refresh()
   }catch(e){fail(task,e.message)}
  }
 }
 function evidence(host,r,x){
  if(!x.refs?.length)return
  const refs=el('div',host,null,'refs')
  for(const a of x.refs){
   const ref=r.refs[a.index]
   if(!ref)continue
   button(refs,a.ref+' · '+ref.name+' · '+ref.location,()=>openPassageDialog(ref,a))
  }
 }
 function buildQuizCard(r,x,i){
  const s=r.state
  const chosen=s.answers?.[i]
  const choicesText=(x.choices||[]).map((c,k)=>String.fromCharCode(65+k)+'. '+c).join('\n')
  const question=(x.q+(choicesText?'\n'+choicesText:'')).slice(0,3000)
  const correctLetter=x.answer!=null?String.fromCharCode(65+x.answer):''
  const correctText=x.answer!=null&&x.choices?.[x.answer]?correctLetter+'. '+x.choices[x.answer]:(x.suggestion||'')
  const answer=[correctText?'正确答案：'+correctText:'',x.why||''].filter(Boolean).join('\n\n').slice(0,24000)
  const chosenLetter=chosen!=null?String.fromCharCode(65+chosen):''
  const mistake=x.answer!=null&&chosen!=null&&chosen!==x.answer
   ?('错选 '+chosenLetter+(x.choices?.[chosen]?'（'+x.choices[chosen]+'）':'')+'，正确答案 '+correctLetter).slice(0,600)
   :'测验薄弱点收藏'
  const firstRef=x.refs?.[0]?r.refs[x.refs[0].index]:r.refs?.[0]
  const source=firstRef?(firstRef.name+' · '+firstRef.location).slice(0,80):''
  const card={
   question,answer,problemType:'Studio 测验',tags:(r.title||'Studio 测验').slice(0,150),
   source,mistake,observation:'Studio 测验一键收藏',images:[],widgets:[]
  }
  const noteRef=x.refs?.map(a=>r.refs[a.index]).find(ref=>ref?.kind==='note'&&ref.noteId&&ref.pageId)
  if(noteRef)card.origin={noteId:noteRef.noteId,noteName:(noteRef.name||'原笔记').slice(0,60),pageId:noteRef.pageId,pageIndex:Number.isInteger(noteRef.pageIndex)?noteRef.pageIndex:-1}
  return card
 }
 function detail(host,r){
  const s=r.state
  if(!s.collected)s.collected={}
  if(!s.weak)s.weak={}
  const top=bar(host,'bar sm-detail-top')
  act(top,'‹ 生成历史',()=>{openId='';refresh()},'ghost-btn')
  el('b',top,(r.reference?'参考稿 · ':'')+r.title,'sm-detail-title')
  act(top,'重新核对并生成',()=>configure(r.kind,'',{...r,id:undefined,count:r.requested||r.count}),'outline-btn').disabled=!!busy
  const metaBar=bar(host,'sm-meta-row')
  el('span',metaBar,tools[r.kind],'sm-tag')
  el('span',metaBar,r.level,'sm-tag')
  el('span',metaBar,r.count+' 项','sm-tag')
  if(r.model)el('span',metaBar,r.model,'sm-tag muted')
  if(r.warning)el('div',host,r.warning,'sm-soft-note')
  if(r.reading)math(el('p',host,null,'original sm-reading'),r.reading)
  const body=el('div',host,null,'sm-reader')
  const openedQuotes=new Set()
  const persist=()=>write(r)
  function explain(box,x,showInline=false){
   if(x.why)math(el('p',box,null,'sm-why'),x.why)
   figure(box,x.figure)
   if(showInline&&x.refs?.length){
    const quoteHost=el('div',box,null,'sm-inline-quotes')
    renderInlineQuotes(quoteHost,r,x)
   }
   evidence(box,r,x)
  }
  function hint(box,x){
   if(x.warning)el('small',box,x.warning,'sm-soft-note')
  }
  function collectOne(x,i,silent=false){
   const card=buildQuizCard(r,x,i)
   s.collected[i]=true
   persist()
   if(collectQuiz)collectQuiz(card)
   else post('collect',{card})
   if(!silent)notice?.('已收进错题本，可随时在「错题集」复习')
  }
  function selfTest(box,x,i){
   math(el('h3',box),x.q)
   hint(box,x)
   x.choices.forEach((choice,k)=>{
    const b=act(box,'',()=>{s.answers[i]=k;persist();display()},'sm-option')
    b.setAttribute('aria-pressed',String(s.answers[i]===k))
    el('span',b,String.fromCharCode(65+k),'sm-opt-key')
    const txt=el('span',b,null,'sm-opt-txt')
    math(txt,(s.answers[i]===k?'已选 · ':'')+choice)
   })
   if(x.suggestion)math(el('p',box,null,'sm-suggestion'),'参考答案（待核对）：'+x.suggestion)
   explain(box,x)
   const actRow=bar(box,'bar sm-quiz-acts')
   act(actRow,s.collected[i]?'✓ 已收进错题本':'＋ 收进错题本',()=>{collectOne(x,i);display()},s.collected[i]?'ghost-btn':'outline-btn')
  }
  function display(){
   body.replaceChildren()
   if(!r.items.length)return
   if(r.reference&&r.kind==='quiz'&&r.items.every(x=>x.answer==null)){
    r.items.forEach((x,i)=>selfTest(body,x,i))
    return
   }
   if(r.kind==='map'){
    const controls=bar(body,'bar sm-map-bar')
    const setZoom=n=>{s.zoom=Math.min(180,Math.max(55,Math.round(n)));persist();display()}
    act(controls,'−',()=>setZoom(s.zoom-15)).disabled=s.zoom<=55
    act(controls,s.zoom+'%',()=>setZoom(100))
    act(controls,'＋',()=>setZoom(s.zoom+15)).disabled=s.zoom>=180
    act(controls,'适应视口',()=>{
     const natural=tree.scrollWidth*(100/s.zoom)
     if(natural>0&&scroller.clientWidth>0){
      const fitted=Math.min(125,Math.max(55,Math.floor((scroller.clientWidth-16)/natural*100)))
      setZoom(fitted)
     }else setZoom(100)
     requestAnimationFrame(()=>{scroller.scrollLeft=0})
    })
    const topBranches=r.items.map((x,i)=>x.parent===0&&r.items.some(y=>y.parent===i+1)?i+1:0).filter(Boolean)
    const allExpanded=!s.folded.length
    act(controls,'全部展开',()=>{s.folded=[];persist();display()}).disabled=allExpanded
    if(topBranches.length){
     act(controls,'只看主干',()=>{s.folded=[...topBranches];persist();display()})
    }
    let widget
    try{widget=exportTree(r)}catch{/* The local tree can exceed widget limits. */}
    act(controls,'导出离线导图',()=>post('html',{w:widget})).disabled=!widget
    const scroller=el('div',body,null,'sm-scroll')
    const tree=el('div',scroller,null,'sm-tree')
    tree.style.fontSize=14*s.zoom/100+'px'
    const countDesc=n=>{
     let total=0
     r.items.forEach((y,j)=>{if(y.parent===n){total+=1+countDesc(j+1)}})
     return total
    }
    function branch(box,n,depth=0){
     const node=el('div',box,null,'sm-node sm-depth-'+Math.min(depth,2))
     const line=el('div',node,null,'sm-line')
     const children=r.items.map((x,i)=>x.parent===n?i+1:0).filter(Boolean)
     const collapsed=s.folded.includes(n)
     if(children.length){
      const desc=collapsed?countDesc(n):0
      const toggle=act(line,collapsed?'＋'+(desc>0?desc:''):'−',()=>{s.folded=collapsed?s.folded.filter(k=>k!==n):s.folded.concat(n);persist();display()},'sm-toggle')
      toggle.setAttribute('aria-expanded',String(!collapsed))
      toggle.setAttribute('aria-label',collapsed?'展开分支':'折叠分支')
     }
     if(n){
      const b=act(line,'',()=>{s.at=n-1;persist();showNode()},'sm-label')
      b.dataset.node=n;math(b,r.items[n-1].q)
     }else el('strong',line,r.title,'sm-root-title')
     if(children.length&&!collapsed){
      const sub=el('div',node,null,'sm-sub')
      children.forEach(k=>branch(sub,k,depth+1))
     }
    }
    branch(tree,0,0)
    const info=el('div',body,null,'sm-node-info')
    function pathOf(idx){
     const trail=[]
     let cur=idx+1,guard=0
     while(cur>0&&cur<=r.items.length&&guard++<16){
      trail.unshift(r.items[cur-1].q)
      cur=r.items[cur-1].parent||0
     }
     trail.unshift(r.title)
     return trail
    }
    function showNode(){
     const idx=Math.min(Math.max(0,s.at||0),r.items.length-1)
     s.at=idx
     const x=r.items[idx];info.replaceChildren()
     tree.querySelectorAll('[data-node]').forEach(b=>b.setAttribute('aria-pressed',String(+b.dataset.node===idx+1)))
     el('small',info,pathOf(idx).join(' › '),'sm-crumb')
     math(el('b',info,null,'sm-node-title'),x.q)
     hint(info,x)
     if(x.why)math(el('p',info,null,'sm-why'),x.why)
     figure(info,x.figure)
     const quoteHost=el('div',info,null,'sm-inline-quotes')
     renderInlineQuotes(quoteHost,r,x)
     evidence(info,r,x)
    }
    showNode()
    return
   }
   const quiz=r.kind==='quiz'
   let scope=scopeFor(r).filter(j=>j>=0&&j<r.items.length)
   if(!scope.length){scope=r.items.map((_,i)=>i);s.scope=scope;delete s.filter}
   if(s.at>=scope.length||s.at<0)s.at=0
   const i=scope[s.at],x=r.items[i],answer=s.answers[i]
   const change=n=>{s.at=Math.min(Math.max(0,n),scope.length-1);s.flipped=false;persist();display()}

   if(quiz){
    const answeredCount=scope.filter(j=>s.answers[j]!=null).length
    const right=scope.filter(j=>r.items[j].answer!=null&&s.answers[j]===r.items[j].answer).length
    const stats=bar(body,'bar sm-stats')
    el('b',stats,'第 '+(s.at+1)+' / '+scope.length+' 题')
    el('small',stats,'已答 '+answeredCount+' · 答对 '+right)
    const prog=el('div',body,null,'sm-progress')
    const fill=el('div',prog,null,'sm-progress-fill')
    fill.style.width=Math.round((answeredCount/Math.max(1,scope.length))*100)+'%'
    const dots=el('div',body,null,'sm-dots')
    scope.forEach((itemIdx,pos)=>{
     const item=r.items[itemIdx],ans=s.answers[itemIdx]
     const st=ans==null?'':item.answer==null?'self':ans===item.answer?'ok':'bad'
     const dot=act(dots,String(pos+1),()=>change(pos),'sm-dot'+(st?' '+st:'')+(pos===s.at?' cur':'')+(s.weak[itemIdx]?' weak':''))
     dot.setAttribute('aria-label','第 '+(pos+1)+' 题')
    })

    if(x.answer==null){
     selfTest(body,x,i)
    }else{
     math(el('h3',body,null,'sm-quiz-q'),x.q)
     hint(body,x)
     const optList=el('div',body,null,'sm-options')
     x.choices.forEach((choice,k)=>{
      const b=act(optList,'',()=>{s.answers[i]=k;persist();display()},'sm-option')
      el('span',b,String.fromCharCode(65+k),'sm-opt-key')
      const txt=el('span',b,null,'sm-opt-txt')
      math(txt,choice)
      if(answer!=null){
       b.disabled=true
       if(k===x.answer){b.classList.add('sm-correct');el('span',b,'✓','sm-opt-mark')}
       else if(k===answer){b.classList.add('sm-wrong');el('span',b,'✗','sm-opt-mark')}
      }
     })
     if(answer!=null){
      const isRight=x.answer===answer
      const verdict=el('div',body,null,'sm-verdict '+(isRight?'ok':'bad'))
      el('b',verdict,isRight?'回答正确':'答错了 · 正确答案 '+String.fromCharCode(65+x.answer))
      const actRow=bar(body,'bar sm-quiz-acts')
      act(actRow,s.collected[i]?'✓ 已收进错题本':'＋ 收进错题本',()=>{collectOne(x,i);display()},s.collected[i]?'ghost-btn':'primary')
      act(actRow,s.weak[i]?'★ 已标薄弱':'☆ 标记薄弱点',()=>{s.weak[i]=!s.weak[i];persist();display()},s.weak[i]?'outline-btn sm-weak-on':'outline-btn')
      if(x.refs?.length){
       const showKey='q'+i
       const showQuote=!isRight||openedQuotes.has(showKey)
       if(isRight&&!showQuote){
        act(actRow,'定位原文',()=>{openedQuotes.add(showKey);display()},'ghost-btn')
       }
       explain(body,x,showQuote)
      }else{
       explain(body,x,false)
      }
     }
    }
    if(answeredCount===scope.length&&scope.length>0){
     const gradable=scope.filter(j=>r.items[j].answer!=null)
     const wrongUncollected=scope.filter(j=>r.items[j].answer!=null&&s.answers[j]!==r.items[j].answer&&!s.collected[j])
     const summary=el('div',body,null,'sm-summary')
     el('b',summary,gradable.length?'本轮完成 · 正确率 '+Math.round(right/gradable.length*100)+'%（'+right+'/'+gradable.length+'）':'本轮自测完成')
     if(wrongUncollected.length){
      act(summary,'一键收录全部错题 ('+wrongUncollected.length+')',()=>{
       wrongUncollected.forEach(j=>collectOne(r.items[j],j,true))
       notice?.('已将 '+wrongUncollected.length+' 道错题收进错题本')
       display()
      },'primary')
     }
    }
    const nav=bar(body,'bar sm-nav')
    act(nav,'上一项',()=>change(s.at-1)).disabled=s.at===0
    act(nav,'下一项',()=>change(s.at+1),'primary').disabled=s.at===scope.length-1
    const misses=r.items.filter((item,k)=>isMissedQuiz(item,s,k)).length
    act(nav,'错题重练 ('+misses+')',()=>{if(redo(r,true))change(0)}).disabled=!misses
    act(nav,'重做全部',e=>{
     if(e.currentTarget.textContent!=='确认重做'){e.currentTarget.textContent='确认重做';return}
     redo(r,false);change(0)
    })
    return
   }

   // Flashcards mode
   const totalCards=r.items.length
   const knownAll=r.items.filter((_,k)=>s.mastery[k]==='known').length
   const vagueAll=r.items.filter((_,k)=>s.mastery[k]==='vague').length
   const againAll=r.items.filter((_,k)=>s.mastery[k]==='again').length
   const reviewCount=vagueAll+againAll
   const activeFilter=s.filter||'all'

   const filterBar=bar(body,'bar sm-card-filters')
   const applyFilter=f=>{
    if(f==='all'){redo(r,false,'all');change(0)}
    else if(redo(r,false,f))change(0)
   }
   act(filterBar,'全部 ('+totalCards+')',()=>applyFilter('all'),activeFilter==='all'?'primary':'outline-btn')
   act(filterBar,'模糊+再记 ('+reviewCount+')',()=>applyFilter('review'),activeFilter==='review'?'primary':'outline-btn').disabled=!reviewCount
   act(filterBar,'会了 ('+knownAll+')',()=>applyFilter('known'),activeFilter==='known'?'primary':'outline-btn').disabled=!knownAll

   const stats=bar(body,'bar sm-stats')
   el('b',stats,(s.at+1)+' / '+scope.length)
   el('small',stats,'会了 '+knownAll+' · 模糊 '+vagueAll+' · 再记 '+againAll)
   const meter=el('div',body,null,'sm-meter')
   if(knownAll)el('span',meter,'','sm-m-known').style.flex=String(knownAll)
   if(vagueAll)el('span',meter,'','sm-m-vague').style.flex=String(vagueAll)
   if(againAll)el('span',meter,'','sm-m-again').style.flex=String(againAll)
   const unrated=totalCards-knownAll-vagueAll-againAll
   if(unrated>0)el('span',meter,'','sm-m-none').style.flex=String(unrated)

   const curState=s.mastery[i]
   const stateLabel=curState==='known'?'会了':curState==='vague'?'模糊':curState==='again'?'再记':''
   if(!x.back){
    math(el('h3',body),x.q)
    hint(body,x);explain(body,x)
   }else{
    hint(body,x)
    const card=act(body,'',()=>{s.flipped=!s.flipped;persist();display()},'sm-card'+(s.flipped?' is-flipped':''))
    const topMeta=el('div',card,null,'sm-card-meta')
    el('small',topMeta,s.flipped?'核心答案 · 轻点翻回正面':'正面提问 · 轻点翻面查看答案')
    if(stateLabel)el('span',topMeta,stateLabel,'sm-badge '+curState)
    const face=el('div',card,null,'sm-card-face')
    math(el('b',face),s.flipped?x.back:x.q)
    if(s.flipped&&x.why){
     const sub=el('div',card,null,'sm-card-why')
     el('small',sub,'记忆点 / 易错对比')
     math(el('p',sub),x.why)
    }
    if(s.flipped){
     const rate=bar(body,'bar sm-rate-bar')
     const rateOpts=[['again','再记','sm-rate-again'],['vague','模糊','sm-rate-vague'],['known','会了','sm-rate-known']]
     for(const [k,t,cls] of rateOpts){
      act(rate,t,()=>{
       s.mastery[i]=k
       if(s.at<scope.length-1)change(s.at+1)
       else{persist();display()}
      },cls+(s.mastery[i]===k?' active':''))
     }
     figure(body,x.figure)
     if(x.refs?.length){
      const quoteBox=el('div',body,null,'sm-inline-quotes')
      const showKey='c'+i
      if(openedQuotes.has(showKey))renderInlineQuotes(quoteBox,r,x)
      const refRow=bar(body,'bar sm-card-refs')
      if(!openedQuotes.has(showKey)){
       act(refRow,'展开原文定位',()=>{openedQuotes.add(showKey);display()},'ghost-btn')
      }
      evidence(refRow,r,x)
     }
    }
   }
   const nav=bar(body,'bar sm-nav')
   act(nav,'上一项',()=>change(s.at-1)).disabled=s.at===0
   act(nav,'下一项',()=>change(s.at+1),'primary').disabled=s.at===scope.length-1
   act(nav,'只练模糊+再记 ('+reviewCount+')',()=>{if(redo(r,false,'review'))change(0)}).disabled=!reviewCount
   act(nav,'全部卡片',()=>{redo(r,false,'all');change(0)})
  }
  display()
 }
 function mount(host,topic){
  load()
  if(storageError){
   const b=el('div',host,storageError,'studio-empty')
   act(b,'重试保存或读取',()=>{
    storageError=''
    if(retryWrite){write(retryWrite.record,retryWrite.remove);retryWrite=null}else{loaded=false;load()}
    refresh()
   })
  }
  if(busy){
   const b=bar(host,'bar sm-busy')
   el('b',b,'正在生成'+tools[busy.opts.kind]+'…')
   act(b,'取消生成',()=>{post('studioCancel',{ticket:busy.ticket});fail(busy,'已取消生成')},'ghost-btn')
  }
  if(failure&&failure.session===current()){
   const f=failure,b=el('div',host,f.text,'studio-empty sm-error')
   act(b,'重新核对',()=>configure(f.opts.kind,'',f.opts))
   act(b,'关闭',()=>{failure=null;refresh()},'ghost-btn')
  }
  const opened=records.find(x=>x.id===openId&&!x.draft)
  if(opened){detail(host,opened);return true}
  const grid=el('div',host,null,'sm-grid')
  Object.entries(tools).forEach(([kind,label],i)=>{
   const b=act(grid,'',()=>configure(kind,topic()),'sm-tool')
   b.dataset.tool=kind;b.disabled=!ids().length||!!busy
   el('span',b,['✓','◫','⑂'][i],'st-ic '+['st-teal','st-amber','st-purple'][i])
   const text=el('span',b)
   el('b',text,label);el('small',text,['理解辨析 · 错题一键收','精炼背诵 · 会/模糊/再记','三层导图 · 点击看原文'][i])
  })
  const head=bar(host,'bar sm-sec-bar')
  el('b',head,'复习记录')
  el('small',head,'离线保存在本机')
  if(!records.length)el('small',host,loaded?'还没有复习作品，点上方工具即可按资料生成。':'正在读取…')
  const list=el('div',host,null,'sm-list')
  for(const r of [...records].sort((a,b)=>b.time-a.time)){
   const row=el('div',list,null,'sm-row')
   const b=act(row,'',()=>{if(r.draft)configure(r.kind,'',r);else{openId=r.id;refresh()}},'sm-open')
   b.disabled=r.draft&&!!busy
   el('b',b,(r.draft?'草稿 · ':r.reference&&!r.items.length?'参考稿 · ':'')+r.title)
   el('small',b,[tools[r.kind],summarizeHistory(r),new Set(r.refs.map(x=>x.docId)).size+' 份来源',new Date(r.time).toLocaleDateString()].join(' · '))
   act(row,'删除',e=>{
    if(e.currentTarget.textContent==='确认删除')write(r,true)
    else e.currentTarget.textContent='确认删除'
   },'ghost-btn').disabled=busy?.draftId===r.id
  }
  return false
 }
 return {mount,receive}
}
