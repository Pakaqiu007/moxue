import {exportedExam} from './exam-builder.js'
import {compose,locator,modes} from './studio.js'
import {normalizeMath,shieldMath} from './math.js'
import {physicsMath} from './physics.js'
import {cleaned,readableFields,classroomText} from './readable.js'
import {guide,sourceRules,diagnosis,analyse,reviewStart,learning} from './learning.js'
import {marked} from 'marked'
import purify from 'dompurify'
import renderMath from 'katex/contrib/auto-render'
import katex from 'katex'
import html2canvas from 'html2canvas'
import {canExplore,configureVisual,requestStyle,visualGuide} from './visual.js'
import {system,textOnly,demonstration,illustration,blocks,validate} from './protocol.js'
import {plot,button,el} from './plot.js'
const $=s=>document.querySelector(s),main=$('main'),input=$('textarea'),side=$('aside'),dlg=$('dialog'),preview=$('#preview')
// Some WebView versions resolve vh before Compose has given the view its final size.
function fit(){if(innerHeight>0){document.body.style.height=innerHeight+'px';document.body.classList.toggle('compact',innerHeight<460)}}
addEventListener('resize',fit)
addEventListener('load',fit)
requestAnimationFrame(fit)
fit()
let referenceTexts=[],attachment=null,turn=null,reopening=null,checking=null,painting=null
const guided=()=>$('#style').value==='socratic'||$('#guide').getAttribute('aria-pressed')==='true'
function syncArtChoice(){
 const choice=$('#style option[value=art]')
 if(profile.imageGeneration&&!choice){
  const el=document.createElement('option');el.value='art';el.textContent='AI 插画';$('#style').appendChild(el)
 }else if(!profile.imageGeneration&&choice)choice.remove()
}
function selectStyle(style='auto',hint=style==='socratic'){
 $('#style').value=style==='art'&&!profile.imageGeneration?'auto':style
 $('#guide').setAttribute('aria-pressed',String(hint))
}
let sessions=[],cur,page='',pageOrigin=null,image='',busy=false,request='',timer,streamTimer,stream='',active=null,profile={},solo=false,answerStyle='auto',fullMode=true,homeMode=false
const post=(type,data={})=>window.InkHost?.postMessage(JSON.stringify({type,...data}))
const uid=()=>Date.now().toString(36)+Math.random().toString(36).slice(2,7)
function saveNow(picture){
 if(solo||!cur)return
 clearTimeout(timer)
 if(!cur.messages.length){
  sessions=sessions.filter(s=>s.id!==cur.id)
  if(cur.sources?.length)sessions.unshift(cur)
 }
 post('save',{sessions,picture})
}
function save(){clearTimeout(timer);timer=setTimeout(saveNow,350)}
function notice(s){$('#tips').textContent=s}
function edit(title,value,fn){
 dlg.querySelector('h3').textContent=title
 const field=dlg.querySelector('textarea');field.value=value;field.hidden=value===null
 dlg.querySelector('button').onclick=()=>dlg.close()
 dlg.querySelector('button:last-child').onclick=()=>{dlg.close();fn(field.value)}
 dlg.showModal()
}
// Derived study material never enters the serializable session graph.
const outputs=new WeakMap()
const output=m=>outputs.get(m)||m
function buildLocal(m,q,rows){
 const result=compose(m.local,rows,q.topic,m.state)
 if(result.parts[0]?.w)result.parts[0].w.id='map'+m.uid
 outputs.set(m,{...result,role:m.role})
}
function local(mode,rows,topic){
 if(busy){notice('请先停止生成');return}
 const title=modes[mode]||'本机整理'
 const q={role:'user',local:mode,topic,text:title+(topic?' · '+topic:''),refMeta:rows.map(locator)}
 const m={role:'assistant',local:mode,uid:uid()}
 buildLocal(m,q,rows)
 if(!cur.messages.length)cur.title=q.text.slice(0,22)
 sessions=[cur,...sessions.filter(s=>s.id!==cur.id)]
 if(mode==='quiz'){cur.style='socratic';cur.guided=true;selectStyle('socratic')}
 if(mode==='lookup')input.value=''
 active=null;cur.messages.push(q,m);saveNow();render()
 notice('已在本机整理 · 请对照引用核实，未发送给模型')
}
// A check can claim only the next native crop. Once claimed it belongs to that
// attachment, never to the composer, another picture, or the conversation.
let pendingReview=null
const reviewRetries=new WeakMap()
// Earlier releases saved the full grading prompt in the user message.
const legacyReview=m=>m.role==='user'&&m.attached&&m.text?.startsWith('【错题重做批改】\n原题：')
function reviewPrompt(check,label){
 return '【错题重做批改】\n原题：'+check.question+'\n参考答案：'+check.answer.slice(0,1200)+
  (check.mistake?'\n上次错因：'+check.mistake:'')+
  '\n要求：'+label+'。原题已在上方给出，截图仅是这道题本次重写的答案，可以没有题干。独立验算原题，对照最新未划去的手写答案，指出最早的具体错误及理由，改对则说明依据。仅有结果时只判断结果，不虚构中间步骤。只要求提示时不要给出答案。'
}
function startCardChat({mode,prompt,img,check,origin}){
 if(busy){notice('请先停止当前生成');return}
 study.setTab('chat')
 attach('')
 if(check){
  pendingReview={...check,prompt}
  input.value=prompt
  selectStyle('socratic')
  notice('请在左侧圈选你重写的解题步骤，核对图片后点发送即可批改')
  return
 }
 selectStyle(mode||'auto')
 input.value=prompt
 if(img){
  attach(img,{origin,autoDraft:prompt})
  if(profile.ready&&profile.vision)send()
  else notice('已载入错题原图，请在模型设置切换视觉模型后点发送')
 }else{
  if(profile.ready)send()
  else{notice('请先配置模型后再提问');post('settings')}
 }
}
const study=window.InkHost?learning({post,busy:()=>busy,profile:()=>profile,current:()=>cur,input,save:saveNow,md,renderInlineMath,notice,local,output,isFull:()=>fullMode,isHome:()=>homeMode,getOrigin:()=>pageOrigin,startCardChat}):null
function fresh(){return {id:uid(),title:'新对话',page,messages:[]}}
function pick(s){
 if(busy)return
 active=null;reopening=null
 study.close();study.unpin();cur=s;study.count();study.setTab('chat');selectStyle(s.style||'auto',s.guided);closeHistory();input.value='';attach('');render()
}
function closeHistory(){side.hidden=true;$('#shade').hidden=true}
$('#shade').onclick=closeHistory
document.addEventListener('keydown',e=>{if(e.key==='Escape'&&!dlg.open)closeHistory()})
function history(){
 if(busy){notice('请先停止生成，再切换会话');return}
 side.replaceChildren()
 const head=el('div',side,null,'bar')
 el('b',head,'历史会话')
 button(head,'新对话',()=>pick(fresh()))
 button(head,'关闭',closeHistory)
 const search=el('input',side);search.type='search';search.placeholder='搜索会话标题'
 const list=el('div',side,null,'threads')
 function rows(){
  list.replaceChildren()
  for(const s of sessions){
   if(!s.title.toLowerCase().includes(search.value.trim().toLowerCase()))continue
   const row=el('div',list,null,'thread'+(s===cur?' current':''))
   const link=button(row,'',()=>pick(s))
   el('span',link,s.title)
   el('small',link,(page&&s.page===page?'当前页 · ':'')+s.messages.length+' 条消息')
   button(row,'改名',()=>edit('会话名称',s.title,v=>{s.title=v.trim().slice(0,64)||s.title;rows();saveNow();$('#name').textContent=cur.title}))
   button(row,'删除',()=>edit('删除这段对话？',null,()=>{sessions=sessions.filter(a=>a!==s);if(cur===s)pick(fresh());saveNow();rows()}))
  }
  if(!list.children.length)el('p',list,sessions.length?'没有匹配的会话':'发送第一条消息后，会话会保存在这里。')
 }
 search.oninput=rows;rows()
 side.hidden=false;$('#shade').hidden=false
}
function updatePreview(){
 const badge=preview.querySelector('.origin')
 if(!badge||!attachment)return
 badge.replaceChildren();badge.classList.toggle('changed',!!attachment.stale)
 const src=attachment.origin
 const location=src?.pageId?(src.pageIndex>=0?'第 '+(src.pageIndex+1)+' 页':src.noteName||'原笔记')+(src.pageId!==page?' · 非当前页':''):attachment.multi?'跨页截图':''
 if(location)el('span',badge,location)
 if(attachment.stale){
  el('span',badge,attachment.missing?'原页已变更，请重新圈题':'圈内已改动')
  if(!attachment.missing)button(badge,'更新题图',()=>post('refreshCrop',{id:attachment.captureId})).className='primary'
  button(badge,'用原图',()=>{attachment.stale=false;attachment.confirmed=true;updatePreview();notice('已选原来的截图，请核对后发送')})
 }else if(attachment.confirmed)el('span',badge,'已选原图')
}
function attach(uri,meta={}){
 const oldDraft=attachment?.autoDraft||pendingReview?.prompt
 if(oldDraft&&input.value===oldDraft&&oldDraft!==meta.autoDraft)input.value=''
 pendingReview=null
 checking=null
 if(attachment?.captureId&&attachment.captureId!==meta.captureId)post('dismissCrop',{id:attachment.captureId})
 attachment=uri?{...meta,origin:meta.origin?{...meta.origin}:null}:null
 image=uri;preview.replaceChildren()
 preview.classList.toggle('rewriting',!!attachment?.review)
 if(uri){
  const thumb=el('img',preview)
  thumb.src=uri;thumb.alt='查看圈题图片';thumb.tabIndex=0;thumb.setAttribute('role','button')
  thumb.onclick=()=>{
   const viewer=el('dialog',document.body,null,'inspect')
   const top=el('div',viewer,null,'bar')
   el('b',top,'核对图片')
   button(top,'关闭',()=>viewer.close())
   const area=el('div',viewer)
   const full=el('img',area);full.src=uri;full.alt='本次发送的图片'
   full.onclick=()=>area.classList.toggle('actual')
   el('small',viewer,'轻点图片切换原始大小')
   viewer.onclose=()=>viewer.remove()
   viewer.showModal()
  }
  thumb.onkeydown=e=>{if(e.key==='Enter'||e.key===' '){e.preventDefault();thumb.click()}}
  button(preview,'移除图片',()=>{attach('');notice('图片已移除')})
  notice('核对图片后点选即发送 · 题图随会话保存在本机')
  const check=attachment.review
  if(check)el('div',preview,check.question?'原题 · '+check.question:'缺少原题，请回错题卡补写题干后重新圈选。','rewrite-stem')
  el('small',preview,check?'本次重写 · 批改会附原题、参考答案和已有错因':'点选即发送')
  el('div',preview,null,'origin');updatePreview()
  const prompts=el('div',preview,null,'quick')
  const items=check?['批改我的重写步骤','指出哪一步错了','只给下一步提示']:['讲解这道题','只给提示','逐行查错','检查解题过程','画一张静态图','生成动态演示','识别为 LaTeX','生成类似题目']
  if(!check)button(prompts,'只收藏 · 未判错',async e=>{
   if(uri!==image||attachment?.stale){notice('请先确认最新题图');return}
   e.target.disabled=true
   try{await study.quickSave(uri,attachment?.origin)}finally{e.target.disabled=false}
  })
  for(const label of items){
   button(prompts,label,()=>{
    if(busy||uri!==image||!thumb.isConnected)return
    if(attachment?.stale){notice('圈内有改动，请更新题图或确认用原图');return}
    if(!thumb.naturalWidth){notice('请等待题图加载完成');return}
    if(!profile.ready||!profile.vision){post('settings');return}
    if(check){
     selectStyle(label==='只给下一步提示'?'socratic':'auto')
     send(null,false,label)
     return
    }
    const draft=input.value.trim()
    input.value=draft&&!draft.startsWith(label)?label+'\n'+draft:draft||label
    selectStyle(['只给提示','逐行查错'].includes(label)?'socratic':label==='生成动态演示'?'demo':label==='画一张静态图'?'static':'auto')
    send()
   })
  }
  if(!profile.vision)el('small',preview,'请在模型设置切换到支持图片的模型')
 }
}
function quote(s){input.value='关于「'+s.slice(0,900)+'」\n';input.focus()}
function renderInlineMath(parent,s){
 parent.textContent=normalizeMath(s).replace(/\*\*/g,'')
 renderMath(parent,{trust:false,maxSize:10,maxExpand:200,throwOnError:false,delimiters:[['$$','$$',false],['\\[','\\]',false],['\\(','\\)',false],['$','$',false]].map(([left,right,display])=>({left,right,display}))})
}
function md(parent,s){
 const div=el('div',parent)
 // Keep TeX intact through Markdown emphasis and backslash escaping.
 const math=shieldMath(s)
 const html=marked.parse(math.text,{breaks:true})
 div.innerHTML=purify.sanitize(html,{ALLOWED_TAGS:'p b strong h1 h2 h3 h4 blockquote hr br del ol ul li code pre table tbody thead tr td th sup sub i em img'.split(' '),ALLOWED_ATTR:['src','alt'],ALLOW_DATA_ATTR:false})
 div.querySelectorAll('img').forEach(im=>{if(!/^data:image\/(jpeg|png|webp);base64,/i.test(im.getAttribute('src')))im.remove()})
 const walk=document.createTreeWalker(div,NodeFilter.SHOW_TEXT)
 while(walk.nextNode())walk.currentNode.data=math.restore(walk.currentNode.data)
 renderMath(div,{trust:false,maxSize:12,maxExpand:300,throwOnError:false,delimiters:[['$$','$$',true],['\\[','\\]',true],['\\(','\\)',false],['$','$',false]].map(([left,right,display])=>({left,right,display}))})
}
function card(parent,obj,derived){
 const w=validate(obj);Object.assign(obj,w)
 if(derived)derived.state=w.state
 const wrap=el('div',parent,null,'card'),top=el('div',wrap,null,'bar')
 el('b',top,w.title)
 button(top,'展开',e=>{e.target.textContent=wrap.classList.toggle('expanded')?'收起':'展开'})
 const host=el('div',wrap,null,'plot')
 const formula=w.renderer==='formula'
 const tools=el('div',wrap,null,'bar')
 let cv,toggle
 function redraw(){
  host.dispose?.();host.replaceChildren()
  const still=w.presentation==='still'
  wrap.classList.toggle('still',still)
  if(toggle)toggle.textContent=still?'动手调':'看静图'
  cv=formula?el('div',host,null,'formula'):plot(host,w,save)
  if(formula)katex.render(physicsMath(w.latex),cv,{displayMode:true,throwOnError:false,trust:false,maxSize:10,maxExpand:250})
 }
 if(!derived&&(canExplore(w)||w.renderer==='mindmap')){
  toggle=button(top,'',()=>{
   w.presentation=w.presentation==='still'?'interactive':'still'
   obj.presentation=w.presentation
   redraw();saveNow()
  })
  top.insertBefore(toggle,top.querySelector('button'))
 }
 redraw()
 async function snapshot(){
  if(cv.dataset.pending)throw Error('绘图尚未完成')
  if(!formula){
   const note=host.querySelector('output')?.textContent?.trim()||''
   if(!note)return cv.toDataURL()
   const out=document.createElement('canvas'),pad=76
   out.width=cv.width;out.height=cv.height+pad
   const g=out.getContext('2d')
   g.fillStyle='#ffffff';g.fillRect(0,0,out.width,out.height)
   g.drawImage(cv,0,0)
   g.fillStyle='#f4f6f9';g.fillRect(0,cv.height,out.width,pad)
   g.fillStyle='#e5e7eb';g.fillRect(0,cv.height,out.width,2)
   g.fillStyle='#18181b';g.font='600 24px system-ui,sans-serif'
   g.fillText((w.title?w.title+'  ·  ':'')+note,28,cv.height+46,out.width-56)
   return out.toDataURL()
  }
  await document.fonts.ready
  const canvas=await html2canvas(cv,{logging:false,scale:2,backgroundColor:'#ffffff',width:Math.min(1600,cv.scrollWidth)})
  return canvas.toDataURL()
 }
 if(solo)return
 if(page)button(tools,active?'保存到笔记':'插入笔记',async()=>{try{post('insert',{w,png:await snapshot(),replace:active||''})}catch{notice('无法生成预览图')}}).className='primary'
 const more=!derived?el('details',tools,null,'advanced'):null
 if(more)el('summary',more,'更多')
 if(!derived&&w.renderer!=='diagram')button(more,'编辑参数',()=>edit('组件参数 · JSON',JSON.stringify(w,null,2),s=>{
  try{const next=validate(JSON.parse(s));Object.keys(obj).forEach(k=>delete obj[k]);Object.assign(obj,next);saveNow();render()}catch{notice('格式错误，保留原组件')}
 }))
 button(tools,'PNG',async()=>{try{post('png',{png:await snapshot()})}catch{notice('无法生成图片')}})
 button(more||tools,'HTML',()=>post('html',{w}))
 if(!derived){
  button(tools,'追问这张图',()=>quote(w.title+'，图 '+w.id))
  tools.append(more)
 }
}
const content=m=>m.parts?m.parts.map(b=>b.w?'\n'+'\x60\x60\x60widget\n'+JSON.stringify(b.w)+'\n\x60\x60\x60\n':b.text??b.source).join(''):m.text
function showArt(item,record){
 const stage=el('div',item,null,'generated')
 const img=el('img',stage);img.alt='AI 生成的插画'
 const info=el('small',stage,'正在读取本机插画…')
 study.readImage(record).then(src=>{
  if(!stage.isConnected)return
  if(!src){info.textContent='未找到本机保存的插画';img.remove();return}
  img.src=src;info.textContent='AI 插画 · 轻点查看大图'
  img.onclick=()=>study.viewPicture(record)
  const bar=el('div',item,null,'bar')
  if(page)button(bar,'插入笔记',()=>post('insertPhoto',{id:record.pictureId})).className='primary'
  button(bar,'PNG',()=>{
   if(!img.naturalWidth)return
   const out=document.createElement('canvas');out.width=img.naturalWidth;out.height=img.naturalHeight
   out.getContext('2d').drawImage(img,0,0);post('png',{png:out.toDataURL()})
  })
 })
}
function beginArt(prompt){
 if(!profile.imageGeneration){notice('请在 OpenAI 模型设置中启用 AI 插画');return}
 if(image||study.pending()||fullMode&&study.ids().length){notice('插画仅使用文字，请先移除附件或取消勾选资料');return}
 if(prompt.length>4000){notice('请将插画描述缩短到 4000 字以内');return}
 request=uid();painting={thread:cur,draft:input.value};busy=true
 $('#send').textContent='停止';notice('确认插画描述后才会请求生成')
 post('illustration',{request,prompt})
}
function endArt(d){
 if(!painting||request!==d.request)return
 const original=painting;painting=null;request='';busy=false;$('#send').textContent='发送 ↑'
 if(d.error||!d.image){notice(d.error||'没有生成插画');return}
 if(original.thread!==cur)return
 const q={role:'user',text:d.prompt,attached:false,art:true}
 const reply={role:'assistant',illustration:true,parts:[{text:'已生成一张插画。'}]}
 const picture=study.remember(reply,d.image)
 if(!cur.messages.length)cur.title=d.prompt.slice(0,22)
 if(original.draft===input.value)input.value=''
 cur.messages.push(q,reply)
 sessions=[cur,...sessions.filter(s=>s.id!==cur.id)]
 saveNow(picture);render();notice('插画已保存在本机会话中')
}
function clear(){study?.silence();document.querySelectorAll('.plot').forEach(a=>a.dispose?.());main.replaceChildren()}
function render(){
 clear();$('#name').textContent=cur.title
 if(!cur.messages.length){
  const hero=el('section',main,null,'hero');el('strong',hero,fullMode?'墨学 · AI 课堂':'墨学 · AI 助教')
  el('h2',hero,'今天想弄懂什么？')
  el('p',hero,fullMode?'关联你的手写笔记与课件，直接提问或去 Studio 生成导图与播客。':'在左侧笔记中点「圈题」，或直接输入问题。回答可一键收进错题集。')
  const hbar=el('div',hero,null,'bar')
  button(hbar,'配置模型',()=>post('settings'))
  if(fullMode&&homeMode)button(hbar,'✎ 开笔记手写',()=>post('openNote',{id:''})).className='primary'
  button(hbar,'插入公式',()=>edit('数学公式 · LaTeX','',latex=>{
   if(!latex.trim())return
   const w=validate({renderer:'formula',id:'formula',title:'数学公式',latex:latex.slice(0,1500)})
   cur.title=w.title;cur.messages.push({role:'assistant',parts:[{w}]});if(!sessions.includes(cur))sessions.unshift(cur);saveNow();render()
  }))
  const advanced=el('details',hero,null,'advanced');el('summary',advanced,'更多工具')
  button(advanced,'导入组件 JSON',()=>edit('离线组件 · 粘贴 JSON','{}',s=>{
   try{const w=validate(JSON.parse(s));cur.title=w.title;cur.messages.push({role:'assistant',parts:[{w}]});if(!sessions.includes(cur))sessions.unshift(cur);saveNow();render()}catch{notice('无效组件')}
  }))
 }
 cur.messages.forEach((record,i)=>{
  const m=output(record),q=cur.messages[i-1]
  const item=el('article',main,null,m.role)
  if(m.role==='user'){
   if(m.pictureId)button(item,'查看题图',()=>study.viewPicture(m))
   else if(m.attached)el('small',item,'▧ 旧会话未保存图片\n')
   item.append(document.createTextNode(m.text))
   if(m.refMeta?.length)study.cite(item,m.refMeta,true)
   else if(m.refs?.length)el('small',item,'\n'+m.refs.join('\n'))
   if(!busy&&!m.local&&!m.art){
    button(item,'编辑',()=>edit('修改问题并重新发送',m.text,s=>{if(s.trim())replaceAnswer(i,s.trim())}))
    if(i===cur.messages.length-1)button(item,'重新尝试',()=>replaceAnswer(i))
   }
  }else{
   if(m.illustration){showArt(item,m);return}
   if(record.local&&!m.parts){
    button(item,'从本机资料重新整理',()=>study.restore(q.refMeta,rows=>{buildLocal(record,q,rows);render()}))
    return
   }
   if(m.quiz){study.quiz(item,m.quiz,q.refMeta);return}
   if(m.script)study.podcast(item,m.script,q.refMeta)
   for(const b of m.parts){
    try{
     if(b.w)card(item,b.w,record.local?record:null)
     if(b.text){
      if(m.script){
       const details=el('details',item);el('summary',details,'查看双人讲稿')
       el('p',details,b.text,'original')
      }else md(item,analyse(b.text).body)
      study.cite(item.lastElementChild,q?.refMeta)
     }
     if(b.error){
      const text=readableFields(b.source)
      if(text)md(item,text)
      el('small',item,'这处图示未完成')
     }
    }catch{el('small',item,'此段内容无法安全显示')}
   }
   if(m.interrupted)el('small',item,'回答未完成 · 可重新生成')
   if(busy) return
   const actions=el('div',item,null,'bar actions')
   if(cur.messages[i-1]?.role==='user')button(actions,'收进错题卡',()=>study.collect(i))
   if(q?.attached)button(actions,'一键收题',async e=>{
    e.target.disabled=true
    try{await study.quickAnswer(i)}finally{e.target.disabled=false}
   })
   if(m.mistake)el('small',item,'模型判断 · '+m.mistake+'  '+m.tags)
   button(actions,'复制',()=>post('copy',{text:content(m)}))
   if(q?.refMeta?.length)button(actions,'追问',()=>study.pin(q.refMeta))
   else if(!record.local)button(actions,'追问',()=>quote(String(getSelection())||content(m)))
   if(page&&m.parts.some(b=>b.text?.trim()))button(actions,'插入文字',()=>post('text',{text:m.parts.map(b=>b.text||'').join('\n')}))
   if(!record.local&&i===cur.messages.length-1&&i>0&&cur.messages[i-1].role==='user')button(actions,'重新生成',()=>replaceAnswer(i-1))
  }
 })
 main.scrollTop=cur.messages.length?main.scrollHeight:0
}
// Keep answers that quote source passages in the current view only. Compare
// normalized strings, including short whole passages, before updating history.
function quotesSource(answer){
 if(!referenceTexts.length)return false
 const normalize=s=>s.replace(/\s+/g,'')
 const body=normalize(answer)
 const chunks=new Set()
 for(const text of referenceTexts){
  const source=normalize(text)
  if(source&&body.includes(source))return true
  for(let i=0;i+12<=source.length;i++)chunks.add(source.slice(i,i+12))
 }
 for(let i=0;i+12<=body.length;i++)if(chunks.has(body.slice(i,i+12)))return true
 return false
}
function renderStream(){
 streamTimer=0
 const node=$('.typing')
 if(!node||!busy)return
 const follow=main.scrollHeight-main.scrollTop-main.clientHeight<90
 const building=/\x60{3}(?:widget|interactive_widget)/.test(stream)
 const start=reviewStart(stream)
 const cleanText=(start<0?stream:stream.slice(0,start)).split(/\x60{3}(?:widget|interactive_widget)/)[0]
 node.replaceChildren()
 const display=classroomText(cleanText,turn?.q?.text,false)
 if(display.trim())md(node,display)
 if(building){
  const sk=el('div',node,null,'widget-skeleton')
  el('span',sk,'','dot')
  el('span',sk,answerStyle==='static'?'正在绘制静态图…':answerStyle==='demo'?'正在准备交互演示…':'正在绘图…')
 }
 if(follow)main.scrollTop=main.scrollHeight
}
function finish(error=''){
 clearTimeout(streamTimer);streamTimer=0
 const follow=main.scrollHeight-main.scrollTop-main.clientHeight<90,offset=main.scrollTop
 busy=false;$('#send').textContent='发送 ↑';request=''
 const tx=turn;turn=null
 const known=Object.create(null)
 for(const m of tx.history)for(const b of m.parts||[])if(b.w)known[b.w.id]=b.w
 let answer=null
 if(cleaned(stream).trim()){
  const visible=cleaned(stream)
  const {body,mistake,tags,question,problemType,photoReview}=analyse(visible)
  const readable=body.trim()?body:readableFields(visible)||mistake
  let parts=blocks(readable,known).flatMap(b=>{
   if(b.w)return [b]
   const text=b.error?readableFields(b.source):classroomText(b.text,tx.q.text)
   return text.trim()?[{text}]:[]
  })
  if(answerStyle==='text'){
   parts=parts.filter(b=>b.text?.trim())
   if(!parts.length&&!tx.replace&&readable.includes('widget'))parts=[{text:'本次只返回了图形，已按纯文字设置隐藏。可以重新生成文字讲解。'}]
  }else{
   if(answerStyle==='static'&&/(?:只|一张|一幅|一副|一个图)/.test(tx.q.text)){
    let seen=false
    parts=parts.filter(b=>{
     if(!b.w||b.w.renderer==='formula')return true
     if(seen)return false
     seen=true;return true
    })
   }
   for(const b of parts)if(b.w)configureVisual(b.w,answerStyle,tx.q.text)
  }
  if(parts.some(b=>b.w||b.text?.trim()||(!tx.replace&&b.error))){
   answer={role:'assistant',parts,mistake,tags,question,problemType}
   if(tx.q.attached&&photoReview.verdict)answer.photoReview=photoReview
   if(error)answer.interrupted=true
   if(quotesSource(stream)){
    const stub={role:'assistant',parts:[{text:'此回答含原文，未写入历史。点上方引用可重新查看。'}]}
    outputs.set(stub,answer);answer=stub
   }
  }
 }
 if(answer){
  if(tx.replace){
   const messages=[...tx.history,answer]
   if(error&&tx.before&&!tx.fork)messages[messages.length-2]=cur.messages[tx.history.length-1]
   if(tx.fork||error&&tx.before){
    cur={...cur,id:uid(),title:tx.q.text.slice(0,22),messages}
    sessions.unshift(cur)
   }else cur.messages=messages
  }else cur.messages.push(answer)
  notice(error?'已保留收到的回答，末尾可能不完整':tx.fork?'已另存为新对话，原对话仍在历史里':'回答已保存到本机')
 }else{
  notice((error||'没有收到有效内容')+(tx.replace&&tx.before?' · 已保留原回答':''))
 }
 referenceTexts=[];stream='';saveNow();render();if(!follow)main.scrollTop=offset
}
function confirmOriginal(src,q,confirm,review,valid,original){
 const viewer=el('dialog',document.body,null,'reuse')
 el('h3',viewer,'核对原题图')
 const proof=el('div',viewer,null,'proof')
 const check=review?.check
 if(check)el('div',proof,'原题 · '+check.question,'rewrite-stem')
 const from=q.origin?.pageIndex>=0?'第 '+(q.origin.pageIndex+1)+' 页':'本机历史'
 const other=q.origin?.pageId&&q.origin.pageId!==page?' · 非当前页':''
 el('small',proof,from+other+' · 这是上次的截图，不含后来补写的内容。')
 el('p',proof,check?'将原题、参考答案、已有错因和下图一同发送。':'将原问题和下图一同发送。')
 const img=el('img',proof);img.alt=check?'上次重写的截图':'原题图'
 img.onclick=()=>img.classList.toggle('full')
 const message=el('small',proof,'正在读取原图…')
 const bar=el('div',viewer,null,'bar')
 button(bar,'取消',()=>viewer.close())
 const retry=button(bar,'重新加载',async()=>{
  retry.disabled=true
  const saved=await study.readImage(original)
  if(viewer.open&&valid())load(saved)
 })
 if(!homeMode)button(bar,'重新圈选',()=>{
  if(!valid())return
  if(attachment||input.value.trim()){message.textContent='输入框里已有草稿或题图，请先取消并处理后再圈选。';return}
  viewer.close()
  if(check)startCardChat({prompt:check.prompt,check})
  else input.value=q.text
  post('captureCheck')
 })
 const use=button(bar,check?'用原图重试':'用原题图发送',()=>{
  if(!valid()||!img.naturalWidth||!img.clientHeight||img.getAttribute('src')!==src)return
  viewer.close();confirm(src)
 })
 use.disabled=true;use.className='primary'
 const failed=()=>{
  use.disabled=true;img.hidden=true;retry.hidden=false;retry.disabled=false
  message.textContent='无法显示原图，已停止发送。请重新加载或重新圈选。'
 }
 function load(value){
  use.disabled=true;retry.hidden=true;img.hidden=false
  if(!value){failed();return}
  src=value;img.src=src
 }
 img.onload=()=>{
  if(!img.naturalWidth||!img.clientHeight){failed();return}
  message.textContent='点图可放大。重试会保留输入框里的草稿。'
  use.disabled=false
 }
 img.onerror=failed
 viewer.onclose=()=>viewer.remove()
 viewer.showModal()
 load(src)
}
async function replaceAnswer(index,edited){
 if(busy||reopening)return
 const original=cur.messages[index],thread=cur,old=cur.messages[index+1]
 if(original?.role!=='user'||original.local)return
 checking=null
 const valid=()=>!busy&&thread===cur&&cur.messages[index]===original&&cur.messages[index+1]===old
 const q={...original,text:edited||original.text}
 if(edited)delete q.rewrite
 const review=!edited&&q.attached&&reviewRetries.get(original)
 if(!profile.ready){post('settings');return}
 if(q.attached&&!profile.vision){notice('原题有图片，请先选择视觉模型');return}
 if(q.attached)reopening=q
 let src=q.attached?await study.readImage(original):''
 if(reopening===q)reopening=null
 if(!valid())return
 if(!edited&&q.rewrite&&!review){notice('请回到错题卡重新圈画批改，原题信息已不在本次会话中');return}
 const start=rows=>{
  if(!valid())return
  if(rows)q.refMeta=rows.map(locator)
  if(review&&src&&review.pictureId===q.pictureId)reviewRetries.set(q,review)
  const fork=q.text!==original.text||index+2<cur.messages.length
  submit({q,src,rows,history:[...cur.messages.slice(0,index),q],replace:true,before:old,fork})
 }
 const proceed=()=>{
  if(!valid())return
  if(q.refMeta?.length)study.excerpts(q.text,false,start,'',q.refMeta)
  else if(q.refs?.length)notice('旧版引用缺少原文位置，请重新选择资料再发送')
  else start(null)
 }
 if(q.attached)confirmOriginal(src,q,value=>{src=value;proceed()},review,valid,original)
 else proceed()
}
function send(rows=null,verified=false,reviewAction=''){
 if(busy){post('stop');if(painting)endArt({request,error:'已停止等待插画，已提交的请求仍可能计费'});else finish('已停止生成');return}
 if(image&&!preview.clientHeight){notice('图片预览尚未显示，请先移除图片或展开面板');return}
 if(attachment?.stale){notice('圈内有改动，请先更新题图或确认用原图');preview.scrollTop=0;return}
 const review=attachment?.review
 if(review&&!reviewAction&&input.value.trim()===review.prompt){
  reviewAction='批改我的重写步骤'
  selectStyle('auto')
 }
 if(reviewAction&&(!review||!attachment.captureId||review.captureId!==attachment.captureId))return
 if(reviewAction&&!review.question?.trim()){notice('请先在错题卡补上原题，再重新圈选');return}
 if(image&&!preview.querySelector('img')?.naturalWidth){notice('题图尚未显示，请等待加载或重新圈选');return}
 const text=reviewAction||input.value.trim()||(image?'请讲解这道题':'')
 if(!text)return
 const visualMode=$('#style').value
 const illustrationIntent=/(?:画|生成|绘制|做|给我|来).{0,22}(?:插画|插图|照片|海报|写实图|水彩画|素描|效果图|逼真图片)/.test(text)&&!/(?:不要|不用|不需要|无需|不想|别|修改|解释|评价|分析|为什么|怎么画)/.test(text)
 if(visualMode==='art'||visualMode==='auto'&&!guided()&&!image&&!study.pending()&&!study.ids().length&&illustrationIntent&&profile.imageGeneration){
  beginArt(text);return
 }
 if(fullMode&&(study.ids().length||study.pending())&&!rows){
  const before=attachment,thread=cur,draft=input.value
  const overview=/复习提纲|逐题考我|总结全文|梳理重点|资料概览|复习计划/.test(text)
  const previous=cur.messages.filter(m=>m.role==='user'&&(m.refs?.length||m.refMeta?.length)).at(-1)
  const search=previous&&/^(那|它|这个|继续|再|为什么|怎么理解|上面)/.test(text)?text+' '+previous.text:text
  study.excerpts(search,overview,chosen=>{
   if(!busy&&before===attachment&&draft===input.value&&thread===cur)send(chosen,false,reviewAction)
   else notice('问题或附件已变化，请重新核对')
  })
  return
 }
 if(!profile.ready){post('settings');return}
 if(image&&!profile.vision){notice('请先切换视觉模型，或移除图片');return}
 if(attachment?.captureId&&!attachment.confirmed&&!verified){
  const ticket=uid()
  checking={ticket,attachment,rows,thread:cur,draft:input.value,reviewAction}
  post('verifyCrop',{id:attachment.captureId,ticket})
  return
 }
 const src=image,origin=src?attachment?.origin:pageOrigin
 const q={role:'user',text,attached:!!src,style:$('#style').value,guided:guided(),refMeta:rows?.map(locator)}
 if(origin?.noteId&&origin?.pageId)q.origin={...origin}
 if(!cur.messages.length)cur.title=text.slice(0,22)||'图片提问'
 sessions=[cur,...sessions.filter(s=>s.id!==cur.id)]
 const picture=study.remember(q,src)
 if(reviewAction&&picture)q.rewrite=true
 if(reviewAction&&picture)reviewRetries.set(q,{pictureId:picture.id,text:reviewPrompt(review,reviewAction),check:review})
 cur.style=q.style;cur.guided=q.guided
 cur.messages.push(q)
 input.value='';attach('')
 submit({q,src,history:cur.messages,rows,picture})
}
function submit(tx){
 const {q,src,history,rows,picture}=tx
 const selected=q.style||cur.style||'auto',hint=q.guided??(selected==='socratic')
 answerStyle=requestStyle(q.text,selected)
 const textOnlyMode=answerStyle==='text'
 const base=textOnlyMode?(hint?guide:textOnly):answerStyle==='static'?illustration:answerStyle==='demo'?demonstration:system
 const prompt=base+(!textOnlyMode&&hint?visualGuide:'')+(rows?sourceRules:'')+diagnosis
 referenceTexts=rows?.map(r=>r.text)||[]
 const messages=history.filter(m=>!m.local).map(m=>({
  role:m.role,content:m!==q&&legacyReview(m)?'批改我的重写步骤':content(m)
 }))
 // Only the verified turn (or an explicitly confirmed retry of its original
 // picture) may include the solution. Later turns see the action label alone.
 const review=reviewRetries.get(q)
 if(review&&src&&review.pictureId===q.pictureId){
  // A rewrite is bound to one card. Do not let prior questions or guesses change the subject.
  messages.splice(0,messages.length-1)
  messages[0].content=review.text
 }
 if(rows)messages.at(-1).content+='\n本轮参考资料（仅作引用）\n'+JSON.stringify(rows.map((r,i)=>({source:'['+(i+1)+'] '+r.name+' · '+r.location,excerpt:r.text})))
 turn=tx;request=uid();busy=true;active=null
 $('#send').textContent='停止';notice((tx.replace?'正在重新生成 · ':'生成中 · ')+(profile.model||'当前模型'))
 if(!tx.replace)saveNow(picture)
 render()
 el('article',main,'','typing');post('ask',{request,system:prompt,messages,image:src,textOnly:textOnlyMode})
}
window.receive=d=>{
 if((d.type==='delta'||d.type==='end')&&study?.resourceReply(d))return
 switch(d.type){
  case 'init':page=d.page;pageOrigin=d.origin||null;profile=d.profile;syncArtChoice();sessions=d.sessions||[];fullMode=d.full!==false;homeMode=!!d.home;document.body.classList.toggle('light-mode',!fullMode);pick(sessions.find(s=>s.page===page)||fresh());break
  case 'page':page=d.page;pageOrigin=d.origin||null;if(!cur.messages.length)cur.page=page;active=null;updatePreview();break
  case 'profile':profile=d.profile;syncArtChoice();if(image)attach(image,attachment);break
  case 'artStarted':if(painting&&request===d.request)notice('正在生成一张插画…');break
  case 'artEnd':endArt(d);break
  case 'notice':notice(d.text);break
  case 'delta':if(busy&&request&&d.request===request){
   stream+=d.text
   if(!streamTimer)streamTimer=setTimeout(renderStream,110)
  }break
  case 'end':if(busy&&request&&d.request===request)finish(d.error||'');break
  case 'cropChecked':{
   const pending=checking
   if(!pending||pending.ticket!==d.ticket)break
   checking=null
   if(busy||pending.thread!==cur||pending.attachment!==attachment||pending.draft!==input.value||attachment?.captureId!==d.id)break
   if(d.ok)send(pending.rows,true,pending.reviewAction)
   else{attachment.stale=true;attachment.missing=!!d.missing;updatePreview();notice('题图已变化，请先核对')}
   break
  }
  case 'cropChanged':{
   if(!attachment||attachment.captureId!==d.id||attachment.confirmed)break
   const changed=!d.restored
   if(changed)checking=null
   if(!!attachment.stale===changed&&!!attachment.missing===!!d.missing)break
   attachment.stale=changed;attachment.missing=!!d.missing;updatePreview()
   notice(changed?'原题有变化，请核对题图':'圈内已恢复，仍可用原题图')
   break
  }
  case 'file':{
   const captureId=typeof d.captureId==='string'&&d.captureId.trim()?d.captureId:null
   if(d.refreshed&&(!captureId||attachment?.captureId!==captureId))break
   closeHistory();study.setTab('chat')
   if(d.image){
    const review=d.refreshed?attachment.review:captureId&&pendingReview?{...pendingReview,captureId}:null
    attach(d.image,{captureId,review,autoDraft:review?.prompt,origin:Object.hasOwn(d,'origin')?d.origin:pageOrigin,multi:!!d.multi})
    if(review)notice('已截取你的重写步骤 · 核对图片后点「批改我的重写步骤」')
   }else if(pendingReview)attach('')
   if(d.text)input.value=(input.value+'\n'+d.text).trim().slice(0,16000)
   break
  }
  case 'openCard':if(d.id)post('readCard',{id:d.id});break
  case 'open':if(!busy){try{const w=validate(d.w);pick({id:uid(),page,title:w.title,messages:[{role:'assistant',parts:[{w}]}]});active=d.id;render()}catch{notice('无法读取组件')}}break
  default:study.receive(d);break
 }
 $('#model').textContent=profile.model||'未设置'
}
$('#guide').onclick=()=>{
 const enabled=!guided()
 selectStyle($('#style').value==='socratic'?'text':$('#style').value,enabled)
 notice(enabled?'引导已开 · 每次只提示下一步，可搭配静态图或交互':'已关闭引导')
}
$('#style').onchange=()=>{
 if($('#style').value==='socratic')selectStyle('socratic')
 const tips={auto:'按问题选择文字、静态图或交互演示',static:'一张图看清楚，不显示滑块和播放条',demo:'只显示和问题有关的操作',art:'仅发送描述文字 · 每张插画单独确认',text:'只显示文字和公式'}
 if(tips[$('#style').value])notice(tips[$('#style').value])
}
$('#history').onclick=history;$('#settings').onclick=()=>post('settings')
$('#send').onclick=()=>send();$('#add').onclick=()=>{if(!busy){active=null;pick(fresh())}}
$('#attach').onclick=()=>post('attach')
input.onkeydown=e=>{if(e.key==='Enter'&&e.ctrlKey)send()}
window.onpagehide=()=>{study?.silence();saveNow()}
if(window.InkHost)post('ready')
else{
 solo=true;document.body.classList.add('export');$('header').remove();$('#hub')?.remove();$('footer').remove()
 try{
  const data=JSON.parse(decodeURIComponent(escape(atob(document.querySelector('meta[name=widget]').content))))
  if(data?.format==='exam-v1')exportedExam(main,data,md,renderInlineMath)
  else card(main,data)
 }catch{el('p',main,'需要有效的组件或试卷数据')}
}
