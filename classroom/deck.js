import {el,button} from './plot.js'
import {causeEditor,focusTools} from './focus.js'

const gradeNames={Again:'再来',Hard:'困难',Good:'掌握',Easy:'轻松'}
const eventNames={collect:'收进错题集',archive:'伴学归档',legacy:'旧版收录',edit:'修订资料',self:'复习自评',checked:'手写检查',help:'借助提示',uncertain:'待确认'}
const dateLabel=at=>at?new Date(at).toLocaleString('zh-CN',{year:'numeric',month:'numeric',day:'numeric',hour:'2-digit',minute:'2-digit'}):'时间未记录'
const join=xs=>xs.filter(Boolean).join(' · ')
const unique=xs=>[...new Set(xs.filter(Boolean))]
const topics=c=>c.topics?.length?c.topics:(c.tags||'').split(/[·,，、]/).map(x=>x.trim()).filter(Boolean)
const causes=c=>c.mistakeTags?.length?c.mistakeTags:c.mistake?[c.mistake]:[]
const isDue=c=>c.due??(c.days<=0)
const subject=c=>c.subject||'未分类'
const resetFilters=()=>({subject:'',section:'',topic:'',cause:'',query:'',due:false,evidence:null})
// Native event IDs are decimal strings. Compare without rounding SQLite's 64-bit values.
export function newerReview(previous,current){
 const before=String(previous||''),after=String(current||'')
 return !before||after.length>before.length||after.length===before.length&&after>before
}
// One state per question. A self-rating can schedule review but never counts as an
// independent pass. Group only the currently visible range, entirely on the device.
const memoryName = {
 repeated:'反复出错',help:'用过提示',self:'仅自评',todo:'待核对',passed:'独立通过'
}
function memoryOf(c){
 if(c.lastCheckPassed)return 'passed'
 if(c.archives>1||c.wrongCount>0||c.againCount>0)return 'repeated'
 if(c.helpCount>0)return 'help'
 if(c.selfCount>0&&!c.checkedCount)return 'self'
 return 'todo'
}
function field(parent,name,value,max,rows=1,options=[]){
 const wrap=el('label',parent,null,'deck-field')
 el('small',wrap,name)
 const control=el(rows===1?'input':'textarea',wrap)
 control.setAttribute('aria-label',name)
 control.maxLength=max;control.value=(value||'').slice(0,max)
 if(rows!==1)control.rows=rows
 if(options.length){
  const list=el('datalist',wrap)
  list.id='choices-'+Math.random().toString(36).slice(2)
  for(const value of options)el('option',list).value=value
  control.setAttribute('list',list.id)
 }
 return control
}
function select(parent,label,values,current,update){
 const input=el('select',parent)
 input.setAttribute('aria-label',label)
 if(label)el('option',input,'全部'+label).value=''
 for(const value of values)el('option',input,value).value=value
 input.value=current
 input.onchange=()=>update(input.value)
 return input
}

// A ticket names one local operation, independent of the course-reference dialog.
// In particular, loading the pictures of a whole paper must never open a card.
export function deckLibrary({post,md,renderInlineMath,sheet,close,notice,photo,openReview,show,refresh,goChat,answer}){
 let cards=[],papers=[],filters=resetFilters(),paper=null,seq=0,indexSeq=0,detailSeq=0
 const pending=new Map()
 const focus=focusTools({sheet,request,open,saved,post,notice,openReview,index,field})
 function request(type,data,done,fail=notice){
  const ticket='book-'+(++seq)
  pending.set(ticket,{type,done,fail})
  post(type,{...data,ticket})
  return ticket
 }
 function receive(d){
  const op=pending.get(d.ticket)
  if(!op||op.type!==d.type)return false
  pending.delete(d.ticket)
  if(d.ok===false)op.fail(d.text||'操作未完成，请重试',d)
  else op.done(d)
  return true
 }
 function index(redraw=true){
  const current=++indexSeq
  request('deckIndex',{},d=>{
   if(current!==indexSeq)return
   cards=d.cards;papers=d.papers
   if(paper){
    const ids=new Set(cards.map(c=>c.id))
    for(const it of paper.items)if(!ids.has(it.cardId))it.missing=true
   }
   refresh(redraw)
  },text=>{if(current===indexSeq)notice(text)})
 }
 function legacy(d){
  cards=d.cards
  if(d.saved)filters=resetFilters()
  index()
 }
 function open(id,initial){
  const turn=++detailSeq
  if(initial)openReview(initial)
  request('deckDetail',{id},d=>{
   if(turn===detailSeq&&d.card.id===id)openReview(d)
  },text=>{if(turn===detailSeq&&!initial)notice(text)})
 }
 function categoryFields(parent,c={},collecting=false){
  const grid=el('div',parent,null,'deck-fields')
  const sub=field(grid,'科目',c.subject,32,1,unique(cards.map(x=>x.subject)))
  const section=field(grid,'板块',c.section,48,1,unique(cards.map(x=>x.section)))
  const source=field(parent,'来源',c.source,80,1,unique(cards.map(x=>x.source)))
  sub.placeholder='如 高数';section.placeholder='如 积分';source.placeholder='如 期中卷第 3 题'
  const causes=collecting?field(parent,'错因标签','',270):null
  if(causes)causes.placeholder='如 漏条件、符号错误'
  return ()=>{
   const data={subject:sub.value.trim(),section:section.value.trim(),source:source.value.trim()}
   if(causes)data.mistakeTags=unique(causes.value.split(/[·,，、]/).map(x=>x.trim()))
   return data
  }
 }
 function edit(c){
  const body=sheet(c?'编辑错题':'手动记错题')
  const stem=c?null:field(body,'题目','',3000,3)
  const category=categoryFields(body,c||{subject:filters.subject==='未分类'?'':filters.subject,section:filters.section})
  const type=field(body,'题型',c?.problemType,80)
  const tags=field(body,'知识点',c?.tags,150)
  tags.placeholder='多个知识点用顿号分隔'
  const labels=field(body,'错因标签',c?.mistakeTags?.join('、'),270)
  labels.placeholder='如 漏条件、符号错误'
  const mistake=field(body,'错因说明',c?.mistake,600,2)
  const recall=c?null:causeEditor(body,{},field)
  const solution=c?null:field(body,'参考答案与解析','',24000,3)
  const status=el('small',body,c?'只修改分类和说明，保留原笔记位置、题图和复习记录。':'可先只填题目，之后再归类。')
  const save=button(body,c?'保存修改':'保存错题卡',()=>{
   if(stem&&!stem.value.trim()){status.textContent='请先填写题目';stem.focus();return}
   const mistakeTags=unique(labels.value.split(/[·,，、]/).map(x=>x.trim()))
   if(mistakeTags.length>8||mistakeTags.some(x=>x.length>32)){status.textContent='最多 8 个错因标签，每个不超过 32 字';return}
   const data={...category(),tags:tags.value.trim(),problemType:type.value.trim(),mistake:mistake.value.trim(),mistakeTags}
   save.disabled=true
   if(!c){
    post('collect',{card:{...data,...recall(),question:stem.value.trim(),answer:solution.value.trim(),images:[],widgets:[]}})
    return
   }
   request('deckEdit',{id:c.id,...data},d=>{
    if(body.isConnected){close();filters=resetFilters();openReview(d)}
    index()
   },text=>{status.textContent=text;save.disabled=false})
  })
  save.className='primary'
 }
 function timeline(box,{card,events}){
  if(!events?.length)return
  const history=el('details',box,null,'deck-history')
  el('summary',history,'复习时间线 · '+events.length+' 条')
  // Historical summaries may give away the solution. Only mount them on demand.
  history.ontoggle=()=>{
   if(!history.open||history.querySelector('ol'))return
   const rows=el('ol',history)
   for(const e of events){
    const row=el('li',rows)
    el('small',row,dateLabel(e.at))
    const result=e.kind==='checked'&&e.result==='correct'?'通过':e.grade?gradeNames[e.grade]:({correct:'通过',wrong:'有误'})[e.result]
    el('b',row,join([eventNames[e.kind]||'复习',result]))
    if(e.summary||e.mistake)el('p',row,unique([e.summary,e.mistake]).join(' · '))
    if(e.hasSnapshot)button(row,'回看当次题目',()=>{
     const body=sheet('当次题目 · '+dateLabel(e.at))
     const status=el('small',body,'正在读取本机记录…')
     request('deckDetail',{id:card.id,eventId:e.id},d=>{
      if(!body.isConnected)return
      if(!d.snapshot){status.textContent='这次未保存原题';return}
      status.remove()
      const snapshot=d.snapshot
      front(body,snapshot)
      button(body,'显示当次解析',ev=>{ev.target.remove();answer(body,snapshot)}).className='outline-btn'
     },text=>{status.textContent=text})
    }).className='outline-btn'
   }
  }
 }
 function front(box,c){
  md(box,c.question||'看图作答')
  for(const im of c.images||[])if(!im.back&&im.src?.startsWith('data:image/jpeg;base64,'))photo(box,im.src)
 }
 function matches(){
  const f=filters,query=f.query.toLowerCase().trim()
  return cards.filter(c=>
   (!f.evidence||f.evidence.has(c.id))&&(!f.due||isDue(c))&&
   (!f.subject||subject(c)===f.subject)&&(!f.section||c.section===f.section)&&
   (!f.topic||topics(c).includes(f.topic))&&(!f.cause||causes(c).includes(f.cause))&&
   (!query||join([c.title,c.tags,c.problemType,c.mistake,...causes(c),subject(c),c.section,c.source]).toLowerCase().includes(query)))
 }
 function evidence(ids,focus){
  filters={...resetFilters(),evidence:new Set(ids),focus}
  show('cards');index()
 }
 function list(box,activeId){
  const top=el('div',box,null,'bar deck-tools')
  if(!cards.length){
   const empty=el('div',box,null,'coach-empty')
   el('b',empty,'收录第一道错题')
   el('p',empty,'直接记下题目，或在课堂回答下点「收进错题卡」。手写检查纠错后也能归档。')
   button(top,'手动记错题',()=>edit()).className='primary'
   button(top,'去对话',goChat).className='outline-btn'
   return
  }
  const focusBar=el('div',box,null,'bar focus-tools')
  button(focusBar,'全库综合推荐',()=>focus.choose(false)).className='primary'
  button(focusBar,'自选薄弱点',()=>focus.choose(true)).className='outline-btn'
  const search=el('input',top,null,'hub-search')
  search.type='search';search.placeholder='搜索题目、来源、知识点或错因';search.value=filters.query
  search.setAttribute('aria-label',search.placeholder)
  button(top,'＋ 记错题',()=>edit()).className='outline-btn'
  const subjects=el('div',box,null,'bar deck-subjects')
  const counts=new Map()
  for(const c of cards)counts.set(subject(c),(counts.get(subject(c))||0)+1)
  function choose(value,count){
   const chip=button(subjects,(value||'全部科目')+' '+count,()=>{
    filters={...resetFilters(),subject:value,query:filters.query,due:filters.due};redraw()
   })
   chip.setAttribute('aria-pressed',String(filters.subject===value))
  }
  function redraw(){box.replaceChildren();list(box,activeId)}
  choose('',cards.length)
  for(const [value,count] of counts)choose(value,count)
  const options=el('div',box,null,'bar deck-filters')
  const inSubject=cards.filter(c=>!filters.subject||subject(c)===filters.subject)
  const inSection=inSubject.filter(c=>!filters.section||c.section===filters.section)
  for(const [name,key,values] of [['板块','section',inSubject.map(c=>c.section)],['知识点','topic',inSection.flatMap(topics)],['错因','cause',inSection.flatMap(causes)]]){
   select(options,name,unique([...values,filters[key]]),filters[key],value=>{
    filters[key]=value
    if(key==='section'){filters.topic='';filters.cause='';redraw()}else update()
   })
  }
  const due=button(options,'待复习',()=>{filters.due=!filters.due;due.setAttribute('aria-pressed',String(filters.due));update()})
  due.setAttribute('aria-pressed',String(filters.due))
  const memory=el('div',box,null,'deck-memory')
  let byMemory=''
  const bar=el('div',box,null,'bar deck-tools')
  const rows=el('div',box,null,'deck-list')
  function update(){
   const pool=matches()
   const counts=new Map()
   for(const card of pool){
    const key=memoryOf(card)
    counts.set(key,(counts.get(key)||0)+1)
   }
   if(!counts.has(byMemory))byMemory=''
   const hits=byMemory?pool.filter(c=>memoryOf(c)===byMemory):pool
   memory.replaceChildren()
   memory.hidden=!pool.length
   if(pool.length){
    el('strong',memory,'复习记录')
    for(const [key,title] of Object.entries(memoryName))if(counts.has(key)){
     const pick=button(memory,title+' '+counts.get(key),()=>{byMemory=byMemory===key?'':key;update()})
     pick.dataset.state=key
     pick.setAttribute('aria-pressed',String(byMemory===key))
    }
    const patterns=new Map()
    for(const card of hits)if(!card.lastCheckPassed){
     for(const label of unique(causes(card))){
      const list=patterns.get(label)||[]
      list.push(card);patterns.set(label,list)
     }
    }
    const recurring=[...patterns].filter(([,group])=>group.length>1).sort((a,b)=>b[1].length-a[1].length)[0]
    if(recurring&&!filters.cause){
     const [label,group]=recurring
     const line=el('div',memory,null,'deck-pattern')
     el('span',line,group.length+' 道题有相同错因 · '+label)
     button(line,'只看这组',()=>{filters.cause=label;filters.evidence=new Set(group.map(c=>c.id));redraw()})
    }
   }
   bar.replaceChildren();rows.replaceChildren()
   el('small',bar,(filters.evidence?'证据卡 · ':'')+hits.length+' 道')
   if(byMemory||Object.values(filters).some(Boolean))button(bar,'清空筛选',()=>{filters=resetFilters();redraw()}).className='deck-clear'
   if(!hits.length){el('small',rows,'没有符合条件的题目，清空筛选后可查看全部错题。');return}
   button(bar,'按当前范围组卷',()=>compose(hits)).className='primary'
   let offset=0
   function more(){
    for(const c of hits.slice(offset,offset+40)){
     const row=el('div',rows,null,'deck-item'+(activeId===c.id?' active':''))
     const meta=el('div',row,null,'bar')
     el('small',meta,join([subject(c),c.section,c.archives>1?'收录 '+c.archives+' 次':'']))
     el('span',meta,isDue(c)?'今日待复习':c.days+' 天后','due-badge'+(isDue(c)?' now':''))
     const topicBtn=button(row,'',()=>open(c.id))
     topicBtn.className='topic'
     renderInlineMath(topicBtn,c.title)
     const details=join([c.tags,c.source])
     button(meta,c.cause?'已记 · '+c.cause:'记错因',()=>focus.memory(c.id)).className='ghost-btn cause-quick'
     if(c.checkedCount||c.selfCount||c.helpCount||c.archives>1){
      const facts=join([c.wrongCount?'核验出错 '+c.wrongCount+' 次':'',c.helpCount?'看过提示 '+c.helpCount+' 次':'',
       c.selfCount?'自评 '+c.selfCount+' 次':'',c.lastCheckPassed?'最近独立核对通过':''])
      if(facts)el('small',row,facts,'deck-facts')
     }
     if(details)el('small',row,details)
    }
    offset+=40
    if(offset<hits.length)button(rows,'更多错题',ev=>{ev.target.remove();more()}).className='outline-btn'
   }
   more()
  }
  search.oninput=()=>{filters.query=search.value;update()}
  update()
 }

 function practice(ids,topic){
  const wanted=new Set(ids)
  const hits=cards.filter(c=>wanted.has(c.id)).slice(0,20)
  if(!hits.length){notice('错题索引已更新，请刷新记忆再试。');index(false);return}
  filters={...resetFilters(),evidence:wanted,focus:topic}
  compose(hits,topic)
 }
 function compose(hits,topic=''){
  const body=sheet('组卷练习')
  const subject=unique(hits.map(c=>c.subject||'未分类'))
  const section=unique(hits.map(c=>c.section||'未分板块'))
  const scope={subject:subject.length===1?hits[0].subject||'':'',section:section.length===1?hits[0].section||'':''}
  const label=join([filters.focus||join([scope.subject,scope.section,filters.topic]),filters.cause?.slice(0,18)])||'错题'
  el('b',body,label+' · '+hits.length+' 道可选')
  el('small',body,'按本机复习记录优先推荐。可调整勾选，原题卷最多 20 题。')
  const pickBar=el('div',body,null,'bar')
  const selection=el('small',pickBar)
  const rows=el('div',body,null,'deck-picks')
  const picks=new Set(hits.slice(0,Math.min(hits.length,5)))
  function update(){
   selection.textContent='已选 '+picks.size+' 道'
   local.disabled=!picks.size
   ai.disabled=!picks.size||picks.size>5
   status.textContent=picks.size>5?'AI 变式卷每次最多选 5 道原题。':'原题卷离线保存。AI 出题前可核对发送内容。'
  }
  const checkboxes=[]
  for(const c of hits){
   const row=el('label',rows)
   const cb=el('input',row);cb.type='checkbox';cb.checked=picks.has(c)
   checkboxes.push(cb)
   const content=el('div',row)
   renderInlineMath(el('b',content),c.title)
   el('small',content,join([c.tags,c.reason||'按当前筛选范围选入']))
   cb.onchange=()=>{
    if(cb.checked&&picks.size>=20){cb.checked=false;status.textContent='一份卷最多选 20 道题';return}
    if(cb.checked)picks.add(c);else picks.delete(c)
    update()
   }
  }
  button(pickBar,'清空',()=>{picks.clear();checkboxes.forEach(cb=>cb.checked=false);update()})
  const controls=el('div',body,null,'deck-compose-actions')
  const status=el('small',controls)
  const actions=el('div',controls,null,'bar')
  const local=button(actions,'原题组卷',()=>{
   const items=[...picks].map(c=>({cardId:c.id,topic:topic||topics(c)[0]||c.problemType||'',reason:c.reason||'按当前筛选范围选入'}))
   local.disabled=ai.disabled=true
   request('deckSavePaper',{paper:{...scope,title:label.slice(0,48)+' · 原题卷',mode:'local',items}},d=>saved(d,body),
    text=>{update();status.textContent=text})
  })
  local.className='primary'
  const ai=button(actions,'AI 变式卷',()=>preview([...picks],hits))
  ai.className='outline-btn'
  update()
 }
 function saved({paper:p},body){
  index(false)
  if(!body.isConnected){notice('练习卷已保存在本机');return}
  close();start(p)
 }
 function preview(chosen,hits=chosen){
  const body=sheet('核对 AI 出题内容')
  const info=el('div',body,null,'coach-confirm-box')
  el('small',info,'正在本机筛选标签…')
  const actions=el('div',body,null,'bar')
  const message=el('small',body)
  const back=button(actions,'返回选题',()=>compose(hits))
  function prepare(){
   const cardIds=chosen.map(c=>c.id)
   const causes=chosen.map(c=>filters.cause?(c.mistakeTags||[]).indexOf(filters.cause):-1)
   if(filters.cause&&causes.includes(-1)){
    info.textContent='所选错因没有对应的标签。请在「编辑归类」补充错因标签，或清空错因筛选后重新预览。'
    return
   }
   request('deckPreview',{cardIds,topic:filters.topic||filters.focus||'',causes},d=>{
    if(!body.isConnected)return
    info.replaceChildren()
    el('b',info,'仅发送下列标签和题数 · 共 '+d.labels.length+' 次模型请求')
    el('small',info,'不发送原题、错因原文、历史、笔记、题图、来源或卡片 ID。确认后使用已配置的模型，可能产生费用。')
    const count=el('select',actions);count.setAttribute('aria-label','变式题数')
    for(let n=d.labels.length;n<=5;n++)el('option',count,n+' 题').value=String(n)
    const goals=el('div',info)
    count.onchange=()=>{
     goals.replaceChildren()
     for(const [i,label] of d.labels.entries()){
      const n=Math.floor(+count.value/d.labels.length)+Number(i<+count.value%d.labels.length)
      el('p',goals,n+' 题 · '+label)
     }
    }
    count.onchange()
    const confirm=button(actions,'确认生成并保存',()=>{
     back.disabled=count.disabled=confirm.disabled=true
     message.textContent='正在生成变式卷…'
     const cancel=button(actions,'取消生成',()=>post('deckCancel',{preview:d.preview}))
     request('deckGenerate',{preview:d.preview,count:Number(count.value),confirmed:true},res=>saved(res,body),text=>{
      if(!body.isConnected)return
      back.disabled=false;message.textContent=text
      count.remove();confirm.remove();cancel.remove()
      button(actions,'重新核对',()=>preview(chosen,hits)).className='outline-btn'
     })
    })
    confirm.className='primary'
   },text=>{info.textContent=text})
  }
  prepare()
 }
 function start(p){
  paper={...p,drafts:[],redo:new Set(),helped:new Set(),saving:new Set()}
  show('papers')
 }
 function shelf(wrap){
  if(paper){renderPaper(wrap,paper);return}
  const bar=el('div',wrap,null,'bar deck-tools')
  el('b',bar,'本机练习卷 · '+papers.length)
  button(bar,'选题组卷',()=>show('cards')).className='primary'
  if(!papers.length){
   const empty=el('div',wrap,null,'coach-empty')
   el('b',empty,'从已收错题开始')
   el('p',empty,'按科目、板块或错因筛选，点「按当前范围组卷」。原题卷可以离线重做，AI 变式卷生成后也能在这里重开。')
  }
  for(const p of papers){
   const row=el('div',wrap,null,'deck-item')
   const open=button(row,p.title,()=>{
    open.disabled=true
    request('deckGetPaper',{id:p.id},d=>{
     open.disabled=false
     if(open.isConnected&&d.paper.id===p.id)start(d.paper)
    },text=>{open.disabled=false;notice(text)})
   })
   open.className='topic'
   el('small',row,join([p.mode==='ai'?'AI 变式':'离线原题',dateLabel(p.createdAt),'已评 '+p.done+' / '+p.count]))
  }
 }
 // A delayed receipt must not dismiss a newer redo, or another question's draft.
 function applyGrade(p,i,cardId,grade,kind,reviewId){
  const item=p.items[i]
  if(!item||item.missing||item.cardId!==cardId||!gradeNames[grade])return false
  if(!newerReview(item.reviewId,reviewId))return false
  Object.assign(item,{grade,kind,reviewId:reviewId||''})
  p.redo.delete(i)
  return true
 }
 function renderPaper(wrap,p){
  const header=el('div',wrap,null,'bar deck-tools')
  button(header,'← 练习卷',()=>{paper=null;show('papers')}).className='ghost-btn'
  el('b',header,p.title)
  const progress=el('small',header)
  function update(){
   progress.textContent='已评 '+p.items.filter((it,i)=>it.grade&&!p.redo.has(i)).length+' / '+p.items.length
  }
  update()
  el('small',wrap,p.mode==='ai'?'每次练习只记一次评分。手写回填或对照解析自评后，可再练一次。草稿仅本次保留。':'先作答，再逐题看解析和自评。自评会加入原题时间线，草稿仅在本次打开时保留。')
  const boxes=p.items.map((it,i)=>{
   const box=el('article',wrap,null,'review-box paper-item')
   el('b',box,'第 '+(i+1)+' 题')
   if(it.missing)el('small',box,'关联错题已删除，本题不可复练。')
   return box
  })
  // Serialize local image reads so twenty large JPEG cards never travel as one packet.
  function load(i){
   if(!wrap.isConnected||i>=boxes.length)return
   const item=p.items[i],box=boxes[i]
   if(item.missing){load(i+1);return}
   if(p.mode==='ai'){renderItem(box,item,i,null);load(i+1);return}
   const status=el('small',box,'正在读取本机原题…')
   request('deckDetail',{id:item.cardId},d=>{
    if(!box.isConnected)return
    status.remove()
    if(d.card.id===item.cardId)renderItem(box,item,i,d.card)
    else el('small',box,'原题不匹配，无法作答。')
    load(i+1)
   },text=>{status.textContent=text;load(i+1)})
  }
  function renderItem(box,item,i,card){
   if(card)front(box,card);else md(box,item.question)
   if(item.step){
    el('small',box,item.step+' · '+(item.proof?'本机已验算 · 只填整数，可带负号':'AI 出题 · 解法待核对'))
    const why=el('details',box)
    el('summary',why,'为什么练这题？（可能提示方法）')
    el('small',why,item.reason)
    why.ontoggle=()=>{
     if(!why.open||p.helped.has(i)||item.grade)return
     p.helped.add(i)
     request('deckLog',{id:item.cardId,kind:'help',paperId:p.id,index:i},()=>index(false),
      text=>{p.helped.delete(i);notice(text)})
    }
   }
   const draft=el('textarea',box,null,'paper-draft')
   draft.setAttribute('aria-label','第 '+(i+1)+' 题作答')
   draft.placeholder='在这里写下答案，或在纸上作答'
   draft.rows=2;draft.maxLength=4000;draft.value=p.drafts[i]||''
   draft.oninput=()=>{p.drafts[i]=draft.value}
   const tools=el('div',box,null,'bar')
   function redo(keepDraft=false){
    p.redo.add(i);p.helped.delete(i)
    if(!keepDraft)p.drafts[i]=''
    update()
    box.querySelectorAll('.plot').forEach(x=>x.dispose?.())
    box.replaceChildren();el('b',box,'第 '+(i+1)+' 题');renderItem(box,item,i,card)
   }
   const write=!card&&button(tools,'',()=>{
    if(item.grade&&!p.redo.has(i))redo(true)
    post('practiceInNote',{paperId:p.id,index:i})
   })
   if(item.step)button(tools,'回看原题',()=>open(item.cardId)).className='ghost-btn'
   if(item.proof){
    const result=el('small',box)
    const graded=item.grade&&!p.redo.has(i)
    if(graded){
     result.textContent=(item.kind==='checked'?'已核验':'自评或求助后')+' · '+(gradeNames[item.grade]||item.grade)
     button(tools,'重新作答',()=>redo()).className='outline-btn'
    }else{
     const check=button(tools,'核验答案',()=>{
      if(p.saving.has(i))return
      const value=draft.value.trim().replace(/−/g,'-')
      if(!/^[+-]?\d{1,8}$/.test(value)){result.textContent='请输入整数答案';return}
      p.saving.add(i);check.disabled=true;updateWrite()
      request('focusCheck',{id:item.cardId,paperId:p.id,index:i,value,reviewId:item.reviewId||''},d=>{
       p.saving.delete(i);applyGrade(p,i,item.cardId,d.grade,d.kind,d.reviewId)
       if(p===paper){refresh(true);notice((d.correct?'答对了':'再检查一下')+(d.assisted?' · 已求助，不计独立迁移':' · 记录已更新'))}
       index(false)
      },text=>{p.saving.delete(i);check.disabled=false;result.textContent=text;updateWrite()})
     })
     check.className='primary'
    }
   }
   function updateWrite(){
    if(!write)return
    write.className='outline-btn'
    write.textContent=item.grade&&!p.redo.has(i)?'✎ 再次手写':'✎ 写入笔记手写'
    write.disabled=p.saving.has(i)
   }
   updateWrite()
   function toggle(title,render){
    let content=null
    const btn=button(tools,'查看'+title,()=>{
     if(content){
      content.querySelectorAll('.plot').forEach(x=>x.dispose?.())
      content.remove();content=null;btn.textContent='查看'+title
     }else{
      content=el('div',box,null,title==='提示'?'coach-hint-box':'coach-exp-box')
      render(content);btn.textContent='隐藏'+title
     }
    })
    btn.className=title==='解析'?'primary':'ghost-btn'
   }
   if(item.hint)toggle('提示',node=>{
    md(node,item.hint)
    if(p.helped.has(i))return
    p.helped.add(i)
    request('deckLog',{id:item.cardId,kind:'help',paperId:p.id,index:i},()=>index(false),
     text=>{p.helped.delete(i);notice(text)})
   })
   toggle('解析',node=>{
    if(item.step&&!p.helped.has(i)&&(!item.grade||p.redo.has(i))){
     p.helped.add(i)
     request('deckLog',{id:item.cardId,kind:'help',solution:true,paperId:p.id,index:i},()=>index(false),
      text=>{p.helped.delete(i);notice(text)})
    }
    if(card)answer(node,card);else md(node,item.explanation)
    if(item.reason)el('small',node,'选题依据 · '+item.reason)
    const grading=el('div',node)
    function grade(){
     grading.replaceChildren()
     const status=el('small',grading)
     if(item.grade&&!p.redo.has(i)){
      const checked=item.kind==='checked'
      status.textContent=(checked?(item.proof?'已核验 · ':'手写检查 · '):'上次自评 · ')+(checked&&item.grade==='Good'?'通过':gradeNames[item.grade]||item.grade)
      button(grading,'再练一次',()=>redo()).className='outline-btn'
      return
     }
     if(p.saving.has(i)){status.textContent='正在保存自评…';return}
     status.textContent='对照答案后自评'
     const grid=el('div',grading,null,'grade-grid')
     for(const [value,name] of Object.entries(gradeNames))button(grid,name,()=>{
      if(p.saving.has(i))return
      p.saving.add(i);updateWrite()
      for(const btn of grid.children)btn.disabled=true
      const data={id:item.cardId,kind:'self',grade:value,paperId:p.id,index:i}
      if(item.reviewId)data.reviewId=item.reviewId
      const finish=(message='')=>{
       p.saving.delete(i)
       if(p!==paper)return
       if(!grading.isConnected){refresh(true);return}
       grade();update();updateWrite()
       if(message)el('small',grading,message,'feedback')
      }
      request('deckLog',data,d=>{
       applyGrade(p,i,item.cardId,value,'self',d.reviewId)
       finish();index(false)
      },(text,d)=>{
       if(!d.stale||p!==paper){finish(text);return}
       request('deckGetPaper',{id:p.id},res=>{
        const next=res.paper.items[i]
        if(res.paper.id===p.id&&next)applyGrade(p,i,next.cardId,next.grade,next.kind,next.reviewId)
        finish(text);index(false)
       },error=>finish(error))
      })
     })
    }
    grade()
   })
  }
  load(0)
 }
 return {focus,receive,index,legacy,open,list,shelf,evidence,practice,timeline,categoryFields,edit,preview,
  get cards(){return cards},get papers(){return papers},leave(){detailSeq++},
  refreshPaper(d){
   index(!paper)
   if(!paper||paper.id!==d.paperId||!Number.isInteger(d.index))return
   if(applyGrade(paper,d.index,d.cardId,d.grade,d.checked?'checked':'self',d.reviewId))refresh(true)
  }}
}
