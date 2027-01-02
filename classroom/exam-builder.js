import {el,button} from './plot.js'
import {examStyles,examJob,examResult,weakPoints} from './revision-model.js'
import {locator} from './studio.js'

const uid=()=>'exam-'+Date.now().toString(36)+'-'+Math.random().toString(36).slice(2,10)
const bar=(host,cls='')=>el('div',host,null,cls?'bar '+cls:'bar')

function checkRow(host,title,checked,extra){
 const label=el('label',host,null,'ex-check-row')
 const box=el('input',label)
 box.type='checkbox'
 box.checked=checked
 const body=el('div',label,null,'ex-check-body')
 el('b',body,title)
 if(extra)extra(body)
 return box
}

function foldBox(host,title,text,renderBody,cls=''){
 if(!text)return
 const details=el('details',host,null,'ex-fold'+(cls?' '+cls:''))
 el('summary',details,title)
 const inner=el('div',details,null,'ex-fold-body')
 renderBody(inner,text)
}

function sourceBadge(r,q){
 if(q.sourceLabel)return q.sourceLabel
 const ref=r.refs?.[q.ref-1]
 if(ref)return '仿 '+[ref.name,ref.location].filter(Boolean).join(' · ')
 return '结合所选真题改编'
}

function portable(r){
 const cleanQ=({q,topic,kind,sourceLabel,hint,solution,trap})=>({q,topic,kind,sourceLabel,hint,solution,trap})
 return {
  format:'exam-v1',
  title:r.title,
  styleName:r.styleName||'',
  points:(r.points||[]).map(({topic,types,warning,weak})=>({topic,types,warning,weak:!!weak})),
  questions:(r.questions||[]).map(cleanQ),
  note:r.note||''
 }
}

export function renderExam(host,r,renderRich,renderInline,controls){
 host.classList.add('ex-paper')
 const head=el('div',host,null,'ex-paper-head')
 el('h2',head,r.title||'考前仿真卷')
 const qs=r.questions||[]
 const grades=r.grades||{}
 const masteredCount=qs.filter((_,i)=>grades[i]==='已吃透').length
 const retryCount=qs.filter((_,i)=>grades[i]==='还需再练').length
 const meta=bar(head,'ex-meta')
 if(r.styleName)el('span',meta,r.styleName,'ex-pill')
 el('span',meta,'共 '+qs.length+' 题','ex-pill')
 if(controls&&(masteredCount||retryCount)){
  el('span',meta,'已吃透 '+masteredCount+' · 还需再练 '+retryCount,'ex-pill is-ok')
 }

 if(r.partial)el('div',host,'部分内容可能未完整收完，已保留收到的全部考点与题目。','ex-soft-note')
 if(r.note){
  const noteBox=el('div',host,null,'ex-note')
  renderRich(noteBox,r.note)
 }

 if(r.points?.length){
  const sec=el('section',host,null,'ex-section')
  const sh=bar(sec,'ex-sec-head')
  el('h3',sh,'真题考点速览')
  el('small',sh,'提炼自所选资料 · '+r.points.length+' 个高频方向')
  const grid=el('div',sec,null,'ex-grid')
  for(const p of r.points){
   const card=el('article',grid,null,'ex-point-card'+(p.weak?' is-weak':''))
   const top=bar(card,'ex-point-top')
   renderInline(el('b',top,null,'ex-point-title'),p.topic||'高频考点')
   if(p.weak)el('span',top,'与你的历史错因重合','ex-weak-badge')
   if(p.types)renderInline(el('div',card,null,'ex-point-types'),p.types)
   if(p.warning)renderInline(el('div',card,null,'ex-point-warn'),'考场留意 · '+p.warning)
  }
 }

 if(!qs.length)return
 const qSec=el('section',host,null,'ex-section')
 const qHead=bar(qSec,'ex-sec-head')
 el('h3',qHead,'考前仿真试卷')
 el('small',qHead,controls?'可直接写入墨学画布手写开刷，并逐题标记掌握进度':'离线独立试卷 · 可直接打印或保存 PDF')

 qs.forEach((q,i)=>{
  const state=grades[i]||''
  const card=el('article',qSec,null,'ex-question'+(state==='已吃透'?' is-mastered':state==='还需再练'?' is-retry':''))
  const qTop=bar(card,'ex-q-top')
  el('span',qTop,String(i+1).padStart(2,'0'),'ex-q-num')
  if(q.kind)el('span',qTop,q.kind,'ex-q-kind')
  if(q.topic)renderInline(el('b',qTop,null,'ex-q-topic'),q.topic)
  el('span',qTop,sourceBadge(r,q),'ex-q-src')

  const stem=el('div',card,null,'ex-q-stem')
  renderRich(stem,q.q)

  foldBox(card,'查看提示',q.hint,renderRich,'is-hint')
  if(q.solution||q.trap){
   const details=el('details',card,null,'ex-fold is-sol')
   el('summary',details,'查看详细解析')
   const inner=el('div',details,null,'ex-fold-body')
   if(q.solution)renderRich(inner,q.solution)
   if(q.trap)renderInline(el('div',inner,null,'ex-trap'),'易错警示 · '+q.trap)
  }
  controls?.(card,q,i)
 })
}

export function exportedExam(host,r,renderRich,renderInline){
 host.classList.add('ex-export')
 const top=bar(host,'ex-export-bar')
 el('small',top,'墨学离线试卷 · 无网络、无账号信息')
 button(top,'打印 / 存为 PDF',()=>window.print()).className='primary'
 renderExam(el('div',host),r,renderRich,renderInline)
}

export function examBuilder({post,profile,current,ids,docs,request,sheet,close,md,math,notice,refresh,recent,goSources,onDeckSaved}){
 let active=false
 let opened=null
 let records=[]
 let selection=new Set()
 let styleId=examStyles[0].id
 let weighted=false
 let listTicket=''
 let job=null
 let collecting=null
 let storageError=''
 let message=''
 let deckTicket=''
 let weak=[]
 let deckError=false
 const writes=new Map()
 const paperJobs=new Map()

 const curStyle=()=>examStyles.find(s=>s.id===styleId)||examStyles[0]
 const redraw=()=>{if(active)refresh()}

 function enter(docId){
  active=true
  opened=null
  message=''
  const available=new Set(docs().map(d=>d.id))
  const preset=[docId,...ids()].filter(x=>x&&available.has(x))
  selection=new Set(preset.slice(0,6))
  if(!selection.size&&docs().length){
   const newest=[...docs()].sort((a,b)=>Number(recent.has(b.id))-Number(recent.has(a.id)))
   selection.add(newest[0].id)
  }
  listTicket=uid()
  post('studioList',{ticket:listTicket})
  if(weighted){
   weak=[]
   deckError=false
   deckTicket=uid()
   post('deckIndex',{ticket:deckTicket})
  }
  redraw()
 }

 function save(rec){
  const ticket=uid()
  writes.set(ticket,{record:rec})
  post('studioPut',{ticket,id:rec.id,record:rec})
 }

 function previewAndConfirm(){
  const selectedIds=[...selection]
  const model=profile().model
  const style=curStyle()
  const activeWeak=weighted?weak:[]
  el('p',sheet('核对组卷资料'),'正在本机读取所选真题与讲义片段…')
  request('retrieve',{ids:selectedIds,query:'',overview:true,scope:'overview',maxItems:12},rows=>{
   const body=sheet('核对组卷资料')
   const parts=(rows||[]).filter(x=>selectedIds.includes(x.docId)&&x.text?.trim()&&(x.kind!=='note'||x.pageId)).slice(0,12)
   if(!parts.length){
    el('p',body,'所选资料暂未提取到可检索文字，请换选包含文字或已完成识别的资料。')
    return
   }
   const missing=docs().filter(d=>selectedIds.includes(d.id)&&!parts.some(x=>x.docId===d.id))
   if(missing.length)el('small',body,'以下资料未读到文字，已自动跳过：'+missing.map(x=>x.name).join('、'))

   const summary=el('div',body,null,'ex-confirm-summary')
   el('b',summary,style.name+' · '+style.desc)
   el('small',summary,'将把下方勾选的片段与来源名称'+(activeWeak.length?'及错题薄弱点':'')+'发送给 '+(model||'当前模型')+' 提炼考点并组卷。')
   if(activeWeak.length){
    const wBox=el('div',summary,null,'ex-weak-chips')
    activeWeak.forEach(w=>el('span',wBox,w,'ex-weak-pill'))
   }

   const checks=parts.map(x=>{
    const item=el('div',body,null,'ex-ref')
    const cb=checkRow(item,x.name+' · '+x.location,true)
    const det=el('details',item)
    const snippet=x.text.replace(/\s+/g,' ').trim()
    el('summary',det,snippet.slice(0,64)+(snippet.length>64?'…':''))
    el('p',det,x.text,'original')
    return cb
   })

   const warn=el('small',body,'','rh-err')
   const foot=bar(body.closest('dialog'),'ex-confirm-foot')
   button(foot,'取消',close).className='ghost-btn'
   button(foot,'开始生成真题仿真卷',()=>{
    if(!profile().ready||model!==profile().model){
     warn.textContent='模型配置已变化，请关闭后重新核对'
     return
    }
    const chosen=parts.filter((_,i)=>checks[i].checked)
    if(!chosen.length){
     warn.textContent='请至少保留 1 段资料'
     return
    }
    const built=examJob(chosen,style,activeWeak)
    if(built.content.length>23000){
     warn.textContent='所选片段总字数超出单次上限，请取消勾选几段后再生成'
     return
    }
    const ticket=uid()
    const refs=chosen.map(locator)
    job={ticket,refs,points:activeWeak,session:current(),style,model}
    message=''
    close()
    redraw()
    post('studioGenerate',{ticket,model,system:built.system,content:built.content,refs})
   }).className='primary'
  })
 }

 function renderConfigure(host){
  const card=el('section',host,null,'ex-config-card')
  const head=bar(card,'ex-sec-head')
  el('b',head,'1. 勾选真题或讲义（1–6 份）')
  const countLabel=el('small',head,'')

  const allDocs=docs().slice().sort((a,b)=>Number(recent.has(b.id))-Number(recent.has(a.id)))
  const updateCount=()=>{
   countLabel.textContent='已选 '+selection.size+' / 6 份'
  }
  updateCount()

  if(!allDocs.length){
   const empty=el('div',card,null,'ex-empty')
   el('p',empty,'资料库里还没有真题或讲义。可以先去「来源 → 资源站」找真题导入，或从本地导入 PDF。')
   button(empty,'去来源导入资料',goSources).className='primary'
  }else{
   const docList=el('div',card,null,'ex-doc-list')
   for(const d of allDocs){
    const cb=checkRow(docList,d.name,selection.has(d.id),body=>{
     const meta=bar(body,'ex-doc-meta')
     el('span',meta,d.kind==='note'?'笔记':'文件','ex-mini-tag')
     if(d.pages>0)el('small',meta,d.pages+' 页')
     if(recent.has(d.id))el('span',meta,'刚导入','ex-recent-badge')
    })
    cb.onchange=()=>{
     if(cb.checked&&selection.size>=6){
      cb.checked=false
      message='最多同时选 6 份真题或讲义，取消一份即可换选'
      redraw()
      return
     }
     if(cb.checked)selection.add(d.id)
     else selection.delete(d.id)
     updateCount()
     if(runBtn)runBtn.disabled=!selection.size||!!(weighted&&deckTicket)
    }
   }
  }

  const styleCard=el('section',host,null,'ex-config-card')
  el('b',styleCard,'2. 选择卷面风格')
  const styleGrid=el('div',styleCard,null,'ex-style-grid')
  for(const s of examStyles){
   const btn=button(styleGrid,'',()=>{styleId=s.id;redraw()})
   btn.className='ex-style-card'
   btn.setAttribute('aria-pressed',String(styleId===s.id))
   el('b',btn,s.name)
   el('small',btn,s.desc)
  }

  const weakBox=el('div',styleCard,null,'ex-weak-toggle')
  const weakCb=checkRow(weakBox,'结合我的错题薄弱点加权出题',weighted,body=>{
   el('small',body,'自动读取错题本高频错因与薄弱板块，优先覆盖重合考点')
  })
  weakCb.onchange=e=>{
   weighted=e.target.checked
   if(weighted){
    weak=[]
    deckError=false
    deckTicket=uid()
    post('deckIndex',{ticket:deckTicket})
   }
   redraw()
  }
  if(weighted){
   const wDetail=el('div',weakBox,null,'ex-weak-detail')
   if(deckTicket){
    el('small',wDetail,'正在读取你的错题本薄弱点…')
   }else if(weak.length){
    const chips=el('div',wDetail,null,'ex-weak-chips')
    weak.forEach(w=>el('span',chips,w,'ex-weak-pill'))
   }else{
    el('small',wDetail,deckError?'暂未读到错题本，将直接按所选真题出卷':'错题本里还没有可汇总的错因，将按所选真题出卷')
   }
  }

  const goRow=bar(styleCard,'ex-go-row')
  let runBtn=null
  if(profile().ready){
   runBtn=button(goRow,'核对资料并生成仿真卷',()=>{
    if(!selection.size){
     message='请先勾选至少 1 份真题或讲义'
     redraw()
     return
    }
    previewAndConfirm()
   })
   runBtn.className='primary'
   runBtn.disabled=!selection.size||!!(weighted&&deckTicket)
  }else{
   button(goRow,'请先配置模型',()=>post('settings')).className='primary'
  }
 }

 function launchHandwrite(r,q){
  if(q.paperId){
   post('practiceInNote',{paperId:q.paperId,index:0})
   return
  }
  const ticket=uid()
  paperJobs.set(ticket,{r,q})
  const item={
   cardId:q.cardId,
   topic:(q.topic||r.title).slice(0,150),
   question:q.q.slice(0,1200),
   hint:(q.hint||'').slice(0,400),
   explanation:[q.solution,q.trap?'易错点：'+q.trap:''].filter(Boolean).join('\n').slice(0,2400),
   ...(!q.solution?{reviewNote:'这题暂无解析，请对照真题与课堂笔记自查'}:{})
  }
  post('deckSavePaper',{ticket,paper:{title:r.title.slice(0,120),mode:'ai',items:[item]}})
 }

 function collectQuestion(r,q,andHandwrite){
  if(q.cardId){
   if(andHandwrite)launchHandwrite(r,q)
   return
  }
  if(collecting)return
  collecting={r,q,andHandwrite}
  post('collect',{
   card:{
    question:q.q.slice(0,3000),
    answer:[q.solution,q.trap?'易错点：'+q.trap:''].filter(Boolean).join('\n\n').slice(0,24000),
    tags:(q.topic||r.title).slice(0,150),
    problemType:(q.kind||'真题仿真').slice(0,80),
    source:sourceBadge(r,q).slice(0,80),
    mistake:(q.trap||'').slice(0,600),
    suggestion:(q.trap||'').slice(0,600),
    observation:'考前仿真卷练习收录',
    images:[],
    widgets:[]
   }
  })
 }

 function renderQuestionControls(card,q,i){
  const r=opened
  const row=bar(card,'ex-q-actions')
  button(row,'✎ 写入笔记手写',()=>collectQuestion(r,q,true)).className='primary'
  const saveBtn=button(row,q.cardId?'✓ 已收进错题集':'＋ 收进错题集',()=>collectQuestion(r,q,false))
  saveBtn.className=q.cardId?'ghost-btn':'outline-btn'
  saveBtn.disabled=!!q.cardId

  const mastery=el('div',row,null,'ex-mastery')
  for(const label of ['还需再练','已吃透']){
   const b=button(mastery,label,()=>{
    r.grades[i]=r.grades[i]===label?'':label
    save(r)
    redraw()
   })
   b.className='ex-grade-chip'+(label==='已吃透'?' is-ok':' is-retry')
   b.setAttribute('aria-pressed',String(r.grades[i]===label))
  }
 }

 function mount(host){
  const top=bar(host,'ex-top')
  button(top,opened?'‹ 我的仿真卷':'‹ Studio',()=>{
   if(opened)opened=null
   else active=false
   message=''
   refresh()
  }).className='ghost-btn'
  el('h3',top,opened?'仿真卷详情':'真题仿真卷')
  if(opened){
   button(top,'导出 / 打印',()=>post('html',{w:portable(opened)})).className='outline-btn'
  }

  if(storageError){
   const warn=bar(host,'ex-warn-bar')
   el('small',warn,storageError)
   button(warn,'重试保存',()=>{
    storageError=''
    for(const r of records)if(r.unsaved)save(r)
    redraw()
   }).className='outline-btn'
  }
  if(message)el('div',host,message,'ex-soft-note')

  if(job){
   const busyBox=bar(host,'sm-busy')
   el('b',busyBox,'正在提炼真题高频考点并组卷…')
   button(busyBox,'取消生成',()=>{
    post('studioCancel',{ticket:job.ticket})
    job=null
    message='已取消本次组卷'
    redraw()
   }).className='ghost-btn'
  }

  if(opened){
   renderExam(el('div',host),opened,md,math,renderQuestionControls)
   return
  }

  if(!job)renderConfigure(host)

  if(records.length){
   const hHead=bar(host,'bar sm-sec-bar')
   el('b',hHead,'已生成的仿真卷')
   el('small',hHead,'离线保存在本机，断网可随时打开')
   const list=el('div',host,null,'sm-list')
   for(const rec of records){
    const row=el('div',list,null,'sm-row')
    const openBtn=button(row,'',()=>{opened=rec;message='';redraw()})
    openBtn.className='sm-open'
    el('b',openBtn,rec.title)
    const done=rec.questions.filter((_,i)=>rec.grades?.[i]==='已吃透').length
    const meta=[
     rec.styleName||'仿真卷',
     rec.questions.length+' 题',
     done?'已吃透 '+done+'/'+rec.questions.length:'',
     new Date(rec.time).toLocaleDateString()
    ].filter(Boolean).join(' · ')
    el('small',openBtn,meta)
    button(row,'删除',e=>{
     if(e.target.textContent!=='确认删除'){e.target.textContent='确认删除';return}
     const ticket=uid()
     writes.set(ticket,{remove:rec})
     post('studioRemove',{id:rec.id,ticket})
    }).className='ghost-btn'
   }
  }
 }

 function receive(d){
  if(deckTicket&&d.ticket===deckTicket&&d.type==='deckIndex'){
   deckTicket=''
   deckError=d.ok===false
   weak=weakPoints(d.cards||[])
   redraw()
   return true
  }

  if(listTicket&&d.ticket===listTicket){
   listTicket=''
   if(d.type==='studioList'){
    const unsaved=records.filter(x=>x.unsaved)
    const stored=(d.records||[]).filter(r=>r?.exam===1&&Array.isArray(r.questions)&&!unsaved.some(u=>u.id===r.id))
    records=[...unsaved,...stored].sort((a,b)=>(b.time||0)-(a.time||0))
   }else{
    message='本机试卷历史暂时无法读取，请稍后重试'
   }
   redraw()
   return true
  }

  if(writes.has(d.ticket)){
   const op=writes.get(d.ticket)
   writes.delete(d.ticket)
   if(d.type==='studioSaved'){
    if(op.remove){
     records=records.filter(x=>x.id!==op.remove.id)
     if(opened?.id===op.remove.id)opened=null
    }else if(op.record){
     delete op.record.unsaved
    }
    if(!records.some(x=>x.unsaved))storageError=''
   }else if(op.remove){
    message='删除未成功，请重试'
   }else if(op.record){
    op.record.unsaved=true
    storageError='本机保存未成功，请检查存储空间后点「重试保存」'
   }
   redraw()
   return true
  }

  if(job&&job.ticket===d.ticket&&d.type==='studioResult'){
   const task=job
   job=null
   if(d.stale||current()!==task.session){
    message='当前课堂会话已切换，请重新选材'
    redraw()
    return true
   }
   const paper=examResult(d.result||'',task.refs,task.points)
   if(!paper.questions.length&&!paper.points.length&&!paper.note){
    message=d.error||'暂未生成有效试题，请检查资料内容后重试'
    redraw()
    return true
   }
   const rec={
    ...paper,
    partial:paper.partial||!!d.incomplete||!!d.error,
    id:uid(),
    kind:'quiz',
    version:1,
    exam:1,
    styleId:task.style.id,
    styleName:task.style.name,
    count:paper.questions.length,
    time:Date.now(),
    refs:task.refs,
    grades:{}
   }
   records.unshift(rec)
   save(rec)
   opened=rec
   redraw()
   return true
  }

  if(collecting&&d.type==='libraryError'){
   collecting=null
   message='收藏到错题集未成功，请重试'
   redraw()
   return true
  }

  if(collecting&&d.type==='deck'&&d.saved){
   const {r,q,andHandwrite}=collecting
   collecting=null
   onDeckSaved?.(d)
   if(d.savedCard){
    q.cardId=d.savedCard
    save(r)
    if(andHandwrite)launchHandwrite(r,q)
    else notice?.('已收进错题集，带出了考点与易错提示')
   }else{
    notice?.('已收进错题集')
   }
   redraw()
   return true
  }

  if(d.type==='deckSavePaper'&&paperJobs.has(d.ticket)){
   const {r,q}=paperJobs.get(d.ticket)
   paperJobs.delete(d.ticket)
   if(d.paper?.id){
    q.paperId=d.paper.id
    save(r)
    launchHandwrite(r,q)
   }else{
    message='未能创建手写练习卷，请再试一次'
    redraw()
   }
   return true
  }

  return false
 }

 return {
  enter,
  receive,
  mount,
  get active(){return active},
  leave(){active=false}
 }
}
