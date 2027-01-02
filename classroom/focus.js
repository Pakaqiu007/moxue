import {el,button} from './plot.js'

export const quickCauses=['思路卡壳','公式记混','审题漏条件','步骤跳步','符号/计算粗心']
const extraCauses=['没方向','没想到方法','选错方法','概念不清','推理或方向错','会方法但执行错','审题遗漏','计算失误','抄写笔误','漏项或漏因子','符号或运算错误','规则应用错误','条件使用错误','推理衔接错误','步骤不符','说不准','识别不清']
const causes=[...quickCauses,...extraCauses]
const aids=['未求助','动笔前看提示','选方法时求助','中途看提示','看过解析','记不清']

function choice(host,name,options,value='',none='暂不选择'){
 const wrap=el('label',host,null,'deck-field')
 el('small',wrap,name)
 const input=el('select',wrap);input.setAttribute('aria-label',name)
 el('option',input,none).value=''
 for(const s of options)el('option',input,s).value=s
 input.value=value||''
 return input
}

export function causeEditor(host,c={},field){
 const area=el('section',host,null,'cause-panel')
 el('b',area,'我当初栽在哪里？')
 let paused=c.pauseAuto==='1'
 if(c.correction){
  const x=c.correction
  if(x.reason)el('p',area,'栽在 · '+x.reason,'card-pitfall')
  if(x.fix)el('p',area,'避坑 · '+x.fix,'card-fix')
  if(x.source||x.location||x.proof){
   const raw=el('details',area,null,'deck-extra')
   el('summary',raw,'查看批改出处')
   for(const line of [x.source,x.location,x.proof])if(line)el('small',raw,line)
  }
 }else{
  if(c.observation)el('small',area,'记录 · '+c.observation)
  if(c.suggestion)el('small',area,'参考提示 · '+c.suggestion)
 }
 if(c.autoCause){
  const autoRow=el('div',area,null,'bar')
  el('small',autoRow,'自动识别 · '+c.autoCause+'（点下方标签即可改判）')
  const pause=button(autoRow,'',()=>{paused=!paused;sync()})
  area._pauseBtn=pause
 }
 const quick=el('div',area,null,'bar cause-chips')
 const memo=field(area,'一句话自定义补记 / 下次避坑',c.memo,180)
 memo.placeholder='例如：移项记得变号，先查定义域'
 const more=el('details',area,null,'deck-extra')
 el('summary',more,'更多细分错因、方法与求助阶段（选填）')
 if((c.cause&&!quickCauses.includes(c.cause))||c.minor||c.method||c.aid)more.open=true
 const fields=el('div',more,null,'deck-fields')
 const main=choice(fields,'主因',causes,c.cause,c.autoCause?'沿用自动识别':'暂不选择')
 const minor=choice(fields,'次因',causes.slice(0,-2),c.minor)
 const method=field(fields,'方法',c.method,32,1,['配方法','受力分析','带符号运算','换元法','链式法则'])
 method.placeholder='例如 配方法'
 const aid=choice(fields,'求助阶段',aids,c.aid,'未记录')
 const buttons=quickCauses.map(s=>button(quick,s,()=>{main.value=main.value===s?'':s;sync()}))
 const sync=()=>{
  const pause=area._pauseBtn
  if(pause){
   pause.hidden=!!main.value
   pause.textContent=paused?'已暂停 · 恢复自动归类':'暂不采用自动归类'
   pause.className='ghost-btn'
  }
  for(const b of buttons)b.className=main.value===b.textContent?'primary':'outline-btn'
  minor.disabled=!causes.slice(0,-2).includes(main.value)
  if(minor.disabled||minor.value===main.value)minor.value=''
 }
 main.onchange=minor.onchange=sync;sync()
 return ()=>({cause:main.value,minor:minor.value,...(c.autoCause?{pauseAuto:paused?'1':''}:{}),method:method.value.trim(),aid:aid.value,memo:memo.value.trim()})
}

export function focusTools({sheet,request,open,saved,post,notice,openReview,index,field,getCards,compose}){
 function amend(c){
  const body=sheet('记错因与避坑')
  const recall=causeEditor(body,c,field)
  const extra=el('details',body,null,'deck-extra')
  el('summary',extra,'科目与知识点归类（选填）')
  const grid=el('div',extra,null,'deck-fields')
  const tags=field(grid,'知识点',c.tags,150),subject=field(grid,'科目',c.subject,32)
  const section=field(grid,'章节',c.section,48),kind=field(grid,'题型',c.problemType,80)
  const bar=el('div',body,null,'bar'),status=el('small',body,'修改仅保存在本机，随时可一键撤销。')
  const save=patch=>{
   if(!body.isConnected)return
   for(const b of bar.querySelectorAll('button'))b.disabled=true
   request('deckEdit',{id:c.id,revision:c.revision,...patch},d=>{
    if(body.isConnected)openReview(d)
    index()
   },text=>{status.textContent=text;for(const b of bar.querySelectorAll('button'))b.disabled=false})
  }
  button(bar,'确认并重算',()=>save({...recall(),tags:tags.value.trim(),subject:subject.value.trim(),section:section.value.trim(),problemType:kind.value.trim()})).className='primary'
  if(c.hasPrevious==='1')button(bar,'撤销上次改判',()=>save({undoCause:true})).className='outline-btn'
 }
 function memory(id){
  request('deckDetail',{id},d=>amend(d.card))
 }
 function quickUndo(c,done){
  request('deckEdit',{id:c.id,revision:c.revision,undoCause:true},d=>{
   done?.(d);index()
  },notice)
 }
 function prepare(keys){
  const body=sheet('核对专练考点')
  const status=el('p',body,'正在整理本次专练范围…')
  request('focusPreview',{keys},d=>{
   if(!body.isConnected)return
   status.textContent='仅向模型发送以下考点与错因标签，不上传原题图片、笔记或记录。'
   const info=el('div',body,null,'cause-panel')
   d.labels.forEach((label,i)=>el('p',info,(i+1)+'　'+label))
   el('small',body,'共 '+d.count+' 题 · 将调用当前模型出题，可手写回填并随时标记掌握。')
   const bar=el('div',body,null,'bar')
   const msg=el('small',body)
   const generate=button(bar,'确认生成针对卷',()=>{
    generate.disabled=true
    msg.textContent='正在生成专练卷…'
    const cancel=button(bar,'取消生成',()=>post('deckCancel',{preview:d.preview}))
    request('focusGenerate',{confirmed:true,preview:d.preview},r=>saved(r,body),text=>{
     cancel.remove();generate.remove();msg.textContent=text
     button(bar,'重新核对',()=>prepare(keys)).className='outline-btn'
    })
   })
   generate.className='primary'
  },text=>{status.textContent=text})
 }
 function fallbackSmart(body,status){
  const all=(getCards?.()||[]).filter(c=>!c.lastCheckPassed)
  const picks=(all.length?all:(getCards?.()||[])).slice(0,5)
  if(!picks.length){
   status.textContent='还没有可练的错题，先收几道错题再开始专练吧。'
   return
  }
  status.textContent='已按最近到期和易错程度为你挑出 '+picks.length+' 道优先题。给错题点个错因标签，后续推荐会更精准。'
  for(const c of picks){
   const box=el('article',body,null,'cause-panel')
   el('b',box,c.title||'错题')
   const why=[c.due||c.days<=0?'今日待复习':'近期错题',c.wrongCount?'曾出错 '+c.wrongCount+' 次':'',c.wrongStep||c.mistake||c.tags].filter(Boolean).join(' · ')
   el('small',box,'为什么挑这道：'+why)
   button(box,'先记个错因',()=>memory(c.id)).className='ghost-btn'
  }
  const bar=el('div',body,null,'bar')
  button(bar,'直接去组卷练习',()=>compose?.(picks)).className='primary'
 }
 function choose(manual){
  const body=sheet(manual?'自选薄弱点':'智能薄弱点专练')
  const status=el('p',body,'正在分析薄弱考点与近期错因…')
  request('focusIndex',{},d=>{
   if(!body.isConnected)return
   const all=d.targets
   if(!all.length){
    fallbackSmart(body,status)
    return
   }
   const filters={}
   if(manual){
    const grid=el('div',body,null,'deck-fields')
    for(const [k,title] of [['subject','科目'],['topic','知识点'],['method','方法'],['cause','错因']]){
     const input=choice(grid,title,[...new Set(all.map(t=>t[k]).filter(Boolean))],'','不限')
     input.onchange=()=>{filters[k]=input.value;draw()}
    }
   }
   const results=el('div',body,null,'focus-results')
   function draw(){
    results.replaceChildren()
    const selected=new Set(),topics=new Set(),sources=new Set()
    const matched=all.filter(t=>Object.entries(filters).every(([k,v])=>!v||v===t[k]))
    const bar=el('div',results,null,'bar')
    const send=button(bar,'核对出题范围',()=>prepare([...selected]))
    send.className='primary'
    const count=el('small',bar)
    const update=()=>{count.textContent='已选 '+selected.size+' / 3 个薄弱点';send.disabled=selected.size===0}
    status.textContent=manual?'按条件筛选想攻克的薄弱点（可选 1–3 个）。':'自动挑出最容易反复丢分的薄弱点，每项都写清推荐原因，可自由增减勾选。'
    if(!matched.length)el('p',results,'没有匹配的薄弱点，换个条件试试。')
    for(const t of matched){
     const box=el('article',results,null,'cause-panel')
     const title=el('label',box,null,'bar')
     const pick=el('input',title);pick.type='checkbox'
     const topic=t.subject+'/'+t.topic
     if(!manual&&t.active&&!topics.has(topic)&&!sources.has(t.id)&&selected.size<3){
      pick.checked=true;selected.add(t.key);topics.add(topic);sources.add(t.id)
     }
     el('b',title,[...new Set([t.subject,t.topic,t.method,t.cause].filter(Boolean))].join(' · '))
     pick.onchange=()=>{
      if(pick.checked&&selected.size>=3){pick.checked=false;notice('一次最多选 3 个薄弱点');return}
      if(pick.checked)selected.add(t.key);else selected.delete(t.key)
      update()
     }
     el('small',box,'为什么练这道 · '+t.reason)
     el('p',box,'练习路径：'+t.steps.join(' → '))
     button(box,'回看原题',()=>open(t.id)).className='ghost-btn'
    }
    update()
   }
   draw()
  },text=>{status.textContent=text})
 }
 return {choose,memory,amend,quickUndo}
}
