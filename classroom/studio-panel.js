import {el,button} from './plot.js'
import {locator} from './studio.js'
import {validate} from './protocol.js'
import {prepare,parseResult,tools,languages,sizes,levels,scopeFor,redo,revision} from './studio-model.js'

const uid=()=>crypto.randomUUID?.()||Date.now().toString(36)+Math.random().toString(36).slice(2)
const bar=host=>el('div',host,null,'bar')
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
 r.items.forEach((x,i)=>{
  const sub=r.items.filter(y=>y.parent===i+1).map(y=>y.q)
  if(!sub.length&&x.parent)return
  if(!sub.length)sub.push(x.why.slice(0,100))
  for(let n=0;n<sub.length;n+=6)branches.push({title:x.q.slice(0,48),items:sub.slice(n,n+6)})
 })
 return validate({renderer:'mindmap',title:'思维导图',root:r.title,branches})
}
export function modelStudio({post,profile,ids,request,current,sheet,close,rerender,isOpen,renderInlineMath:math}){
 let records=[],loaded=false,listTicket='',busy=null,failure=null,openId='',storageError='',retryWrite=null
 const writes=new Map()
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
 function configure(kind,topic='',draft){
  if(busy)return
  const allowed=[...ids()]
  if(draft&&!draft.refs.every(r=>allowed.includes(r.docId))){
   const b=sheet('需要重新勾选来源')
   el('p',b,'请在「来源」重新勾选以下资料，再核对当前片段。')
   for(const name of new Set(draft.refs.map(r=>r.name)))el('b',b,name)
   return
  }
  el('p',sheet('核对来源'),'正在本机读取…')
  const display=rows=>{
   const host=sheet('自定义'+tools[kind])
   if(!rows.length){
    el('p',host,'没有匹配的片段，请换个关键词或跨来源抽样。')
    act(host,'跨来源抽样',()=>configure(kind))
    return
   }
   const form=el('div',host,null,'sm-form')
   const fields=el('div',form,null,'sm-fields')
   const count=pick(fields,kind==='map'?'节点数量':'数量',sizes,draft?.count??(kind==='map'?5:3))
   const level=pick(fields,'难度',levels,draft?.level??'进阶')
   const language=pick(fields,'语言',languages,draft?.language??languages[0])
   const fig=el('label',fields,'包含解释配图','sm-field'),picture=el('input',fig)
   picture.type='checkbox';picture.checked=!!draft?.picture
   el('small',form,'配图按模型给出的关系在本机绘制，不上传原图。结果与进度保存在本机，稍后生成只存草稿。')
   const focus=el('textarea',form);focus.placeholder='自定义侧重，例如比较两种方法的适用条件'
   focus.maxLength=400;focus.rows=2;focus.value=draft?.focus??topic
   el('b',form,'核对本轮引用 · '+rows.length+' 段')
   el('small',form,'当前为局部抽样或检索结果。展开查看原文，取消勾选可排除片段。')
   const checks=rows.map(r=>{
    const box=el('div',form,null,'source excerpt-row')
    const label=el('label',box),cb=el('input',label)
    cb.type='checkbox';cb.checked=true
    el('b',label,r.name+' · '+r.location)
    const det=el('details',box)
    el('summary',det,r.text.slice(0,56)+(r.text.length>56?'…':''))
    el('p',det,r.text,'original')
    return cb
   })
   const model=profile().model
   const msg=el('div',form,'','feedback'),actions=bar(host.closest('dialog'))
   const consent=el('small',actions,null,'sm-consent')
   function selected(){return rows.filter((_,i)=>checks[i].checked)}
   function update(){
    const a=selected()
    consent.textContent='仅把勾选的 '+new Set(a.map(x=>x.docId)).size+' 份来源、'+a.length+' 段原文及生成要求发送给 '+(model||'当前模型')+'。'
   }
   checks.forEach(c=>c.onchange=update);update()
   function submit(later){
    try{
     const chosen=selected()
     const opts={kind,count:+count.value,level:level.value,picture:picture.checked,language:language.value,focus:focus.value}
     const job=prepare(opts,chosen,ids())
     const refs=chosen.map(locator),time=Date.now()
     if(later){
      write({...opts,refs,version:1,draft:true,id: draft?.id||uid(),time,title:opts.focus||'待生成'+tools[kind]})
      close();refresh();return
     }
     if(!profile().ready)throw Error('模型未配置，请先设置 API 密钥，再重新核对。')
     if(profile().model!==model)throw Error('模型已切换，请重新打开并核对。')
     if(busy)return
     const ticket=uid()
     busy={ticket,job,session:current(),opts,refs,model,draftId:draft?.id}
     failure=null;openId='';close();refresh()
     post('studioGenerate',{ticket,model,refs,system:job.system,content:job.content})
    }catch(e){msg.textContent=e.message;msg.scrollIntoView({block:'nearest'})}
   }
   act(actions,'稍后生成',()=>submit(true))
   if(!profile().ready)act(actions,'配置模型',()=>{close();post('settings')})
   act(actions,'立即生成',()=>submit(false),'primary')
  }
  if(draft)request('restorePassages',{refs:draft.refs},display)
  else request('retrieve',{ids:allowed,query:topic,overview:!topic},display)
 }
 function fail(task,text){
  failure={text,session:task.session,opts:{...task.opts,refs:task.refs,id:task.draftId}}
  busy=null;refresh()
 }
 function receive(d){
  if(d.type==='studioList'&&listTicket&&d.ticket===listTicket){
   loaded=true;listTicket=''
   records=d.records.filter(r=>r?.version===1&&Object.hasOwn(tools,r.kind)&&Array.isArray(r.refs)&&(r.draft||Array.isArray(r.items)&&r.items.length&&r.state))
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
   if(d.error){fail(task,d.error);return}
   try{
    const rec={...parseResult(d.result,task.job),time:Date.now(),id:task.draftId||uid(),model:task.model}
    busy=null;failure=null;write(rec)
    if(current()===task.session&&isOpen()&&!openId)openId=rec.id
    refresh()
   }catch(e){fail(task,e.message)}
  }
 }
 function evidence(host,r,x){
  const refs=el('div',host,null,'refs')
  for(const a of x.refs){
   const ref=r.refs[a.index]
   button(refs,a.ref+' · '+ref.name+' · '+ref.location,()=>request('readPassage',locator(ref),([row])=>{
    const body=sheet(ref.name+' · '+ref.location)
    if(!row||row.pageId!==ref.pageId||row.docId!==ref.docId||row.location!==ref.location||revision(row.text)!==ref.revision){
     el('p',body,'原文已变化，无法核实旧依据。请更新资料后重新生成。');return
    }
    const p=el('p',body,null,'original')
    p.append(row.text.slice(0,a.at));el('mark',p,row.text.slice(a.at,a.at+a.length));p.append(row.text.slice(a.at+a.length))
    if(row.kind==='note'&&row.pageId)act(body,'跳到笔记这一页',()=>{close();post('jumpPassage',{...locator(row),ticket:'jump'})})
   }))
  }
 }
 function detail(host,r){
  const top=bar(host)
  act(top,'‹ 生成历史',()=>{openId='';refresh()})
  el('b',top,r.title)
  el('small',host,tools[r.kind]+' · '+r.model+' · '+r.level+' · '+r.language+'　模型生成，请对照依据核实')
  const s=r.state,body=el('div',host,null,'sm-reader')
  const persist=()=>write(r)
  function explain(box,x){
   math(el('p',box,null,'sm-why'),x.why)
   figure(box,x.figure)
   evidence(box,r,x)
  }
  function display(){
   body.replaceChildren()
   if(r.kind==='map'){
    const controls=bar(body)
    const setZoom=n=>{s.zoom=Math.min(180,Math.max(60,n));persist();display()}
    act(controls,'−',()=>setZoom(s.zoom-20)).disabled=s.zoom===60
    act(controls,s.zoom+'%',()=>setZoom(100))
    act(controls,'＋',()=>setZoom(s.zoom+20)).disabled=s.zoom===180
    act(controls,'全部展开',()=>{s.folded=[];persist();display()})
    act(controls,'导出离线导图',()=>post('html',{w:exportTree(r)}))
    const scroller=el('div',body,null,'sm-scroll')
    const tree=el('div',scroller,null,'sm-tree')
    tree.style.fontSize=14*s.zoom/100+'px'
    function branch(box,n){
     const node=el('div',box,null,'sm-node')
     const line=el('div',node,null,'sm-line')
     const children=r.items.map((x,i)=>x.parent===n?i+1:0).filter(Boolean)
     const collapsed=s.folded.includes(n)
     if(children.length){
      const toggle=act(line,collapsed?'＋':'−',()=>{s.folded=collapsed?s.folded.filter(k=>k!==n):s.folded.concat(n);persist();display()},'sm-toggle')
      toggle.setAttribute('aria-expanded',String(!collapsed))
     }
     if(n){
      const b=act(line,'',()=>{s.at=n-1;persist();showNode()},'sm-label')
      b.dataset.node=n;math(b,r.items[n-1].q)
     }else el('strong',line,r.title)
     if(children.length&&!collapsed){
      const sub=el('div',node,null,'sm-sub')
      children.forEach(k=>branch(sub,k))
     }
    }
    branch(tree,0)
    const info=el('div',body,null,'sm-node-info')
    function showNode(){
     const x=r.items[s.at];info.replaceChildren()
     tree.querySelectorAll('[data-node]').forEach(b=>b.setAttribute('aria-pressed',String(+b.dataset.node===s.at+1)))
     math(el('b',info),x.q);explain(info,x)
    }
    showNode()
    return
   }
   const quiz=r.kind==='quiz',scope=scopeFor(r),i=scope[s.at],x=r.items[i],answer=s.answers[i]
   const right=scope.filter(j=>s.answers[j]===r.items[j].answer).length
   const known=scope.filter(j=>s.mastery[j]==='known').length
   const stats=bar(body)
   el('b',stats,(s.at+1)+' / '+scope.length)
   el('small',stats,quiz?'本轮答对 '+right+' 题':'本轮已掌握 '+known+' 张')
   const change=n=>{s.at=n;s.flipped=false;persist();display()}
   if(quiz){
    math(el('h3',body),x.q)
    x.choices.forEach((choice,k)=>{
     const b=act(body,'',()=>{s.answers[i]=k;persist();display()},'sm-option')
     math(b,String.fromCharCode(65+k)+'　'+choice)
     if(answer!=null){
      b.disabled=true
      if(k===x.answer)b.classList.add('sm-correct')
      else if(k===answer)b.classList.add('sm-wrong')
     }
    })
    if(answer!=null){
     el('b',body,(x.answer===answer?'答对了':'答错了')+' · 正确答案 '+String.fromCharCode(65+x.answer))
     explain(body,x)
    }
   }else{
    const card=act(body,'',()=>{s.flipped=!s.flipped;persist();display()},'sm-card')
    el('small',card,s.flipped?'背面 · 点按返回问题':'正面 · 点按翻面')
    math(el('b',card),s.flipped?x.back:x.q)
    if(s.flipped){
     explain(body,x)
     const rate=bar(body)
     for(const [key,t] of [['again','再练'],['known','已掌握']]){
      act(rate,t,()=>{s.mastery[i]=key;change(Math.min(scope.length-1,s.at+1))},s.mastery[i]===key?'primary':'outline-btn')
     }
    }
   }
   const nav=bar(body)
   act(nav,'上一项',()=>change(s.at-1)).disabled=s.at===0
   act(nav,'下一项',()=>change(s.at+1),'primary').disabled=s.at===scope.length-1
   const misses=r.items.filter((item,k)=>quiz?s.answers[k]!=null&&s.answers[k]!==item.answer:s.mastery[k]==='again').length
   act(nav,(quiz?'错题重练':'只练未掌握')+' ('+misses+')',()=>{if(redo(r,true))change(0)}).disabled=!misses
   act(nav,quiz?'重做全部':'全部卡片',e=>{
    if(quiz&&e.currentTarget.textContent!=='确认重做'){e.currentTarget.textContent='确认重做';return}
    redo(r,false);change(0)
   })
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
   const b=bar(host)
   el('b',b,'正在生成'+tools[busy.opts.kind]+'…')
   act(b,'取消生成',()=>{post('studioCancel',{ticket:busy.ticket});fail(busy,'已取消，已提交的请求可能计费。')})
  }
  if(failure&&failure.session===current()){
   const f=failure,b=el('div',host,f.text,'studio-empty sm-error')
   act(b,'重新核对',()=>configure(f.opts.kind,'',f.opts))
   act(b,'关闭',()=>{failure=null;refresh()})
  }
  const opened=records.find(x=>x.id===openId&&!x.draft)
  if(opened){detail(host,opened);return true}
  const grid=el('div',host,null,'sm-grid')
  Object.entries(tools).forEach(([kind,label],i)=>{
   const b=act(grid,'',()=>configure(kind,topic()),'sm-tool')
   b.dataset.tool=kind;b.disabled=!ids().length||!!busy
   el('span',b,['✓','◫','⑂'][i],'st-ic '+['st-teal','st-amber','st-purple'][i])
   const text=el('span',b)
   el('b',text,label);el('small',text,['答题与错题重练','翻面与掌握标记','展开分支查依据'][i])
  })
  const head=bar(host)
  el('b',head,'生成历史')
  el('small',head,'本机全部课程 · 可离线复习')
  if(!records.length)el('small',host,loaded?'还没有作品。选择工具，核对片段后再发送。':'正在读取…')
  const list=el('div',host,null,'sm-list')
  for(const r of [...records].sort((a,b)=>b.time-a.time)){
   const row=el('div',list,null,'sm-row')
   const b=act(row,'',()=>{if(r.draft)configure(r.kind,'',r);else{openId=r.id;refresh()}},'sm-open')
   b.disabled=r.draft&&!!busy
   el('b',b,(r.draft?'草稿 · ':'')+r.title)
   el('small',b,[tools[r.kind],r.count+' 项',new Set(r.refs.map(x=>x.docId)).size+' 份来源',new Date(r.time).toLocaleDateString()].join(' · '))
   act(row,'删除',e=>{
    if(e.currentTarget.textContent==='确认删除')write(r,true)
    else e.currentTarget.textContent='确认删除'
   },'ghost-btn').disabled=busy?.draftId===r.id
  }
  return false
 }
 return {mount,receive}
}
