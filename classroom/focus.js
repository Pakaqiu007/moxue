import {el,button} from './plot.js'

const causes=['没方向','没想到方法','选错方法','概念不清','推理或方向错','会方法但执行错','审题遗漏','计算失误','抄写笔误','说不准','识别不清']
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
 el('b',area,'我卡在哪里？')
 if(c.observation)el('small',area,'收题记录 · '+c.observation)
 if(c.suggestion)el('small',area,'模型建议 · '+c.suggestion+'（仅供参考）')
 const quick=el('div',area,null,'bar')
 const fields=el('div',area,null,'deck-fields')
 const main=choice(fields,'主因',causes,c.cause,'跳过 / 清除')
 const minor=choice(fields,'次因',causes.slice(0,-2),c.minor)
 const method=field(fields,'方法',c.method,32,1,['配方法','受力分析','带符号运算','换元法','链式法则'])
 method.placeholder='例如 配方法'
 const aid=choice(fields,'求助阶段',aids,c.aid,'未记录')
 const memo=field(area,'给下次的自己留一句',c.memo,180)
 const buttons=['没方向','没想到方法','选错方法','计算失误','抄写笔误'].map(s=>button(quick,s,()=>{main.value=s;sync()}))
 const sync=()=>{
  for(const b of buttons)b.className=main.value===b.textContent?'primary':'outline-btn'
  minor.disabled=!causes.slice(0,-2).includes(main.value)
  if(minor.disabled||minor.value===main.value)minor.value=''
 }
 main.onchange=minor.onchange=sync;sync()
 el('small',area,'主因以本人选择为准。可跳过，稍后再改。填上知识点或方法后可定向练习。')
 return ()=>({cause:main.value,minor:minor.value,method:method.value.trim(),aid:aid.value,memo:memo.value.trim()})
}

export function focusTools({sheet,request,open,saved,post,notice,openReview,index,field}){
 function amend(c){
  const body=sheet('错因记忆')
  const recall=causeEditor(body,c,field)
  const grid=el('div',body,null,'deck-fields')
  const tags=field(grid,'知识点',c.tags,150),subject=field(grid,'科目',c.subject,32)
  const section=field(grid,'章节',c.section,48),kind=field(grid,'题型',c.problemType,80)
  const bar=el('div',body,null,'bar'),status=el('small',body,'只保存在本机。原判定与当时快照保留在时间线。')
  const save=patch=>{
   if(!body.isConnected)return
   for(const b of bar.querySelectorAll('button'))b.disabled=true
   request('deckEdit',{id:c.id,revision:c.revision,...patch},d=>{
    if(body.isConnected)openReview(d)
    index()
   },text=>{status.textContent=text;for(const b of bar.querySelectorAll('button'))b.disabled=false})
  }
  button(bar,'确认并重算',()=>save({...recall(),tags:tags.value.trim(),subject:subject.value.trim(),section:section.value.trim(),problemType:kind.value.trim()})).className='primary'
  if(c.hasPrevious==='1')button(bar,'撤销上次改判',()=>save({cause:c.previousCause||'',minor:c.previousMinor||''})).className='outline-btn'
 }
 function memory(id){
  request('deckDetail',{id},d=>amend(d.card))
 }
 function prepare(keys){
  const body=sheet('确认针对性出题')
  const status=el('p',body,'本机正在核对选择…')
  request('focusPreview',{keys},d=>{
   if(!body.isConnected)return
   status.textContent='仅发送下列学习标签、阶段、题型要求和随机变化编号。不会发送图片、原题、笔记、记忆短句、来源或历史。'
   const info=el('div',body,null,'cause-panel')
   d.labels.forEach((label,i)=>el('p',info,(i+1)+'　'+label))
   el('small',body,'共 '+d.count+' 题 · 使用当前配置的模型，可能产生费用。数值题由模型设计参数与解答，本机验算后排版。')
   const bar=el('div',body,null,'bar')
   const msg=el('small',body)
   const generate=button(bar,'确认生成针对卷',()=>{
    generate.disabled=true
    msg.textContent='生成并核验中…'
    const cancel=button(bar,'取消生成',()=>post('deckCancel',{preview:d.preview}))
    request('focusGenerate',{confirmed:true,preview:d.preview},r=>saved(r,body),text=>{
     cancel.remove();generate.remove();msg.textContent=text
     button(bar,'重新核对',()=>prepare(keys)).className='outline-btn'
    })
   })
   generate.className='primary'
  },text=>{status.textContent=text})
 }
 function choose(manual){
  const body=sheet(manual?'自选薄弱点':'全库综合推荐')
  const status=el('p',body,'正在读取已确认的错因…')
  request('focusIndex',{},d=>{
   if(!body.isConnected)return
   const all=d.targets
   if(!all.length){
    status.textContent='还没有确认过的薄弱点。打开一道错题，点「记错因」，选主因并填知识点或方法。暂不确定的题不会自动加入。'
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
    const update=()=>{count.textContent='已选 '+selected.size+' / 3 个目标';send.disabled=selected.size===0}
    status.textContent=manual?'按条件交集筛选，可选 1 至 3 个目标。':'优先练起步和方法，兼顾不同知识点。独立迁移通过后降权。可调整勾选。'
    if(!matched.length)el('p',results,'没有匹配目标，请调整条件。')
    for(const t of matched){
     const box=el('article',results,null,'cause-panel')
     const title=el('label',box,null,'bar')
     const pick=el('input',title);pick.type='checkbox'
     const topic=t.subject+'/'+t.topic
     if(!manual&&t.active&&!topics.has(topic)&&!sources.has(t.id)&&selected.size<3){
      pick.checked=true;selected.add(t.key);topics.add(topic);sources.add(t.id)
     }
     el('b',title,[t.subject,t.topic,t.method,t.cause].filter(Boolean).join(' · '))
     pick.onchange=()=>{
      if(pick.checked&&selected.size>=3){pick.checked=false;notice('一次最多选 3 个目标');return}
      if(pick.checked)selected.add(t.key);else selected.delete(t.key)
      update()
     }
     el('small',box,t.reason)
     el('p',box,t.steps.join(' → '))
     button(box,'回看来源与记录',()=>open(t.id)).className='ghost-btn'
    }
    update()
   }
   draw()
  },text=>{status.textContent=text})
 }
 return {choose,memory,amend}
}
