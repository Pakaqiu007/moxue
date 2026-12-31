import {compose,locator,modes} from './studio.js'
import {guide,sourceRules,diagnosis,analyse,learning} from './learning.js'
import {marked} from 'marked'
import purify from 'dompurify'
import renderMath from 'katex/contrib/auto-render'
import katex from 'katex'
import html2canvas from 'html2canvas'
import {system,textOnly,demonstration,blocks,validate} from './protocol.js'
import {plot,button,el} from './plot.js'
const $=s=>document.querySelector(s),main=$('main'),input=$('textarea'),side=$('aside'),dlg=$('dialog'),preview=$('#preview')
// Some WebView versions resolve vh before Compose has given the view its final size.
function fit(){if(innerHeight>0){document.body.style.height=innerHeight+'px';document.body.classList.toggle('compact',innerHeight<460)}}
addEventListener('resize',fit)
addEventListener('load',fit)
requestAnimationFrame(fit)
fit()
let referenceTexts=[]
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
 if(mode==='quiz')cur.style=$('#style').value='socratic'
 if(mode==='lookup')input.value=''
 active=null;cur.messages.push(q,m);saveNow();render()
 notice('已在本机整理 · 请对照引用核实，未发送给模型')
}
let reviewCheck=null
function startCardChat({mode,prompt,img,check}){
 if(busy){notice('请先停止当前生成');return}
 study.setTab('chat')
 if(check){
  reviewCheck=check
  input.value=prompt
  $('#style').value='socratic'
  if(img)attach(img)
  notice('请在左侧圈选你重写的解题步骤，核对图片后点发送即可批改')
  return
 }
 reviewCheck=null
 $('#style').value=mode||'auto'
 input.value=prompt
 if(img){
  attach(img)
  if(profile.ready&&profile.vision)send()
  else notice('已载入错题原图，请在模型设置切换视觉模型后点发送')
 }else{
  if(profile.ready)send()
  else{notice('请先配置模型后再提问');post('settings')}
 }
}
const study=window.InkHost?learning({post,current:()=>cur,input,save:saveNow,md,renderInlineMath,notice,local,output,isFull:()=>fullMode,isHome:()=>homeMode,getOrigin:()=>pageOrigin,startCardChat}):null
function fresh(){return {id:uid(),title:'新对话',page,messages:[]}}
function pick(s){
 if(busy)return
 active=null
 study.close();study.unpin();cur=s;study.count();study.setTab('chat');$('#style').value=s.style||'auto';closeHistory();input.value='';attach('');render()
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
function attach(uri){
 image=uri;preview.replaceChildren()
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
  el('small',preview,'点选即发送')
  const prompts=el('div',preview,null,'quick')
  const items=reviewCheck?['批改我的重写步骤','指出哪一步错了','只给下一步提示']:['讲解这道题','只给提示','逐行查错','检查解题过程','生成动态演示','识别为 LaTeX','生成类似题目']
  for(const label of items){
   button(prompts,label,()=>{
    if(busy||uri!==image||!thumb.isConnected)return
    if(!thumb.naturalWidth){notice('请等待题图加载完成');return}
    if(!profile.ready||!profile.vision){post('settings');return}
    const draft=input.value.trim()
    if(reviewCheck){
     const ctx='【错题重做批改】\n原题：'+reviewCheck.question+'\n参考答案：'+reviewCheck.answer.slice(0,1200)+
      (reviewCheck.mistake?'\n上次错因：'+reviewCheck.mistake:'')+
      '\n要求：'+label+'。请仔细看我刚手写重做的截图，先明确判断是否做对；如果有错，精确指出哪一步错了、为什么错；如果做对了给予肯定并提醒易错点。'
     input.value=ctx
     $('#style').value=label==='只给下一步提示'?'socratic':'auto'
     reviewCheck=null
    }else{
     input.value=draft&&!draft.startsWith(label)?label+'\n'+draft:draft||label
     $('#style').value=['只给提示','逐行查错'].includes(label)?'socratic':label==='生成动态演示'?'demo':'auto'
    }
    send()
   })
  }
  if(!profile.vision)el('small',preview,'请在模型设置切换到支持图片的模型')
 }
}
function quote(s){input.value='关于「'+s.slice(0,900)+'」\n';input.focus()}
function normalizeMath(s){
 if(typeof s!=='string'||!s)return ''
 let t=s
  .replace(/\f(rac|orall)/g,'\\f$1')
  .replace(/\t(heta|an|au|imes|ext|riangle|ilde|op|o(?=\b|[^a-z]))/g,'\\t$1')
  .replace(/\x08(eta|egin|inom|ar|m|ig|oldsymbol|oxed)/g,'\\b$1')
  .replace(/\r(ight|ho|m(?=\b|\{))/g,'\\r$1')
  .replace(/\\\\([()[\]])/g,'\\$1')
  .replace(/\\\\(frac|dfrac|tfrac|int|iint|iiint|oint|sum|prod|lim|sqrt|sin|cos|tan|cot|sec|csc|arcsin|arccos|arctan|ln|log|exp|theta|pi|alpha|beta|gamma|delta|lambda|mu|omega|phi|psi|sigma|rho|tau|epsilon|varepsilon|partial|nabla|infty|cdot|cdots|times|div|pm|mp|le|leq|ge|geq|neq|approx|equiv|to|rightarrow|Rightarrow|left|right|text|mathrm|mathbf|mathbb|vec|hat|bar|overline|underline|begin|end|quad|qquad)/g,'\\$1')
  .replace(/`(\$\$?[^`\n]+\$\$?|\\\[[^`\n]+\\\]|\\\([^`\n]+\\\))`/g,'$1')
  .replace(/`([^`\n]*\\(?:frac|dfrac|int|sum|sqrt|lim|theta|pi|sin|cos|tan|partial|infty|cdot|times|vec|left|right)[^`\n]*)`/g,'$$$1$')
 if(!/\$|\\\(|\\\[/.test(t)&&/\\(?:frac|dfrac|tfrac|int|iint|oint|sum|prod|sqrt|lim|partial|nabla|infty|theta|alpha|beta|gamma|delta|lambda|omega|pi|cdot|times|le|ge|neq|approx|to|rightarrow|left|right|vec|hat|bar)(?![a-zA-Z])/.test(t)){
  t=t.replace(/((?:\\(?:frac|dfrac|tfrac|int|iint|oint|sum|prod|sqrt|lim|partial|nabla|infty|theta|alpha|beta|gamma|delta|lambda|omega|pi|sin|cos|tan|ln|log|exp|cdot|times|pm|le|leq|ge|geq|neq|approx|to|rightarrow|left|right|vec|hat|bar|text|mathrm)(?![a-zA-Z])|[A-Za-z0-9_{}^()+\-*/=.,<>|!'[\]\s])+)/g,m=>{
   return /\\[a-zA-Z]+/.test(m)?'$'+m.trim()+'$':m
  })
 }
 return t
}
function renderInlineMath(parent,s){
 parent.textContent=normalizeMath(s).replace(/\*\*/g,'')
 renderMath(parent,{trust:false,maxSize:10,maxExpand:200,throwOnError:false,delimiters:[['$$','$$',false],['\\[','\\]',false],['\\(','\\)',false],['$','$',false]].map(([left,right,display])=>({left,right,display}))})
}
function md(parent,s){
 const div=el('div',parent)
 // Keep TeX intact through Markdown emphasis and backslash escaping.
 const math=[]
 const clean=normalizeMath(s)
 const html=marked.parse(clean.replace(/\$\$[\s\S]*?\$\$|\\\[[\s\S]*?\\\]|\\\([\s\S]+?\\\)|\$[^$\n]+?\$/g,m=>'MXFORMULA'+(math.push(m)-1)+'END'),{breaks:true})
 div.innerHTML=purify.sanitize(html,{ALLOWED_TAGS:'p b strong h1 h2 h3 h4 blockquote hr br del ol ul li code pre table tbody thead tr td th sup sub i em img'.split(' '),ALLOWED_ATTR:['src','alt'],ALLOW_DATA_ATTR:false})
 div.querySelectorAll('img').forEach(im=>{if(!/^data:image\/(jpeg|png|webp);base64,/i.test(im.getAttribute('src')))im.remove()})
 const walk=document.createTreeWalker(div,NodeFilter.SHOW_TEXT)
 while(walk.nextNode())walk.currentNode.data=walk.currentNode.data.replace(/MXFORMULA(\d+)END/g,(v,i)=>math[i]??v)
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
 const cv=formula?el('div',host,null,'formula'):plot(host,w,save),tools=el('div',wrap,null,'bar')
 if(formula)katex.render(w.latex,cv,{displayMode:true,throwOnError:false,trust:false,maxSize:10,maxExpand:250})
 async function snapshot(){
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
 if(!derived)button(tools,'编辑',()=>edit('组件参数 · JSON',JSON.stringify(w,null,2),s=>{
  try{const next=validate(JSON.parse(s));Object.keys(obj).forEach(k=>delete obj[k]);Object.assign(obj,next);saveNow();render()}catch{notice('格式错误，保留原组件')}
 }))
 button(tools,'PNG',async()=>{try{post('png',{png:await snapshot()})}catch{notice('无法生成图片')}})
 button(tools,'HTML',()=>post('html',{w}))
 if(!derived)button(tools,'追问',()=>quote(w.title+'，组件 '+w.id))
}
const content=m=>m.parts?m.parts.map(b=>b.w?'\n'+'\x60\x60\x60widget\n'+JSON.stringify(b.w)+'\n\x60\x60\x60\n':b.text??b.source).join(''):m.text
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
  button(hbar,'导入组件 JSON',()=>edit('离线组件 · 粘贴 JSON','{}',s=>{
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
   if(!busy&&!m.local)button(item,'编辑',()=>{
    if(m.attached&&!image){notice('请先重新附图，核对后再编辑发送');return}
    edit('修改后重新发送，从这里继续',m.text,s=>{if(s.trim()){input.value=s;send(false,null,i)}})
   })
  }else{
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
      }else md(item,b.text)
      study.cite(item.lastElementChild,q?.refMeta)
     }
     if(b.error){el('div',item,'组件未运行 · '+b.error,'error');el('pre',item,b.source)}
    }catch{el('small',item,'此段内容无法安全显示')}
   }
   if(busy) return
   const actions=el('div',item,null,'bar actions')
   if(cur.messages[i-1]?.role==='user')button(actions,'收进错题卡',()=>study.collect(i))
   if(m.mistake)el('small',item,'错因 · '+m.mistake+'  '+m.tags)
   button(actions,'复制',()=>post('copy',{text:content(m)}))
   if(q?.refMeta?.length)button(actions,'追问',()=>study.pin(q.refMeta))
   else if(!record.local)button(actions,'追问',()=>quote(String(getSelection())||content(m)))
   if(page&&m.parts.some(b=>b.text?.trim()))button(actions,'插入文字',()=>post('text',{text:m.parts.map(b=>b.text||'').join('\n')}))
   if(!record.local&&i===cur.messages.length-1&&i>0&&cur.messages[i-1].role==='user')button(actions,'重新生成',()=>{if(cur.messages[i-1].attached&&!image){notice('请重新附图后再生成');return}send(true)})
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
 const cleanText=stream.split(/\x60{3}(?:widget|interactive_widget|review)/)[0]
 node.replaceChildren()
 if(cleanText.trim())md(node,cleanText)
 if(building){
  const sk=el('div',node,null,'widget-skeleton')
  el('span',sk,'','dot')
  el('span',sk,'正在构建交互演示…')
 }
 if(follow)main.scrollTop=main.scrollHeight
}
function finish(error){
 clearTimeout(streamTimer);streamTimer=0
 const follow=main.scrollHeight-main.scrollTop-main.clientHeight<90,offset=main.scrollTop
 busy=false;$('#send').textContent='发送 ↑';request=''
 const known={}
 for(const m of cur.messages)for(const b of m.parts||[])if(b.w)known[b.w.id]=b.w
 if(stream){
  const {body,mistake,tags,question,problemType}=analyse(stream)
  let parts=blocks(body,known)
  if(answerStyle==='text'||answerStyle==='socratic'){
   parts=parts.filter(b=>b.text?.trim())
   if(!parts.length)parts=[{text:'本次仅返回了图形，已按纯文字设置隐藏。可以重新生成文字讲解。'}]
  }
  const answer={role:'assistant',parts,mistake,tags,question,problemType}
  if(quotesSource(stream)){
   const stub={role:'assistant',parts:[{text:'此回答含原文，未写入历史。点上方引用可重新查看。'}]}
   outputs.set(stub,answer)
   cur.messages.push(stub)
  }else cur.messages.push(answer)
 }
 if(error)notice(error)
 referenceTexts=[];stream='';saveNow();render();if(!follow)main.scrollTop=offset
}
function send(retry=false,rows=null,editIndex=null){
 if(busy){post('stop');finish('已停止生成');return}
 if(image&&!preview.clientHeight){notice('图片预览尚未显示，请先移除图片或展开面板');return}
 const text=retry?cur.messages.at(-2)?.text:input.value.trim()||(image?'请讲解这道题':'')
 if(!text)return
 if(fullMode&&(study.ids().length||study.pending())&&!rows){
  const before=image
  const overview=/复习提纲|逐题考我|总结全文|梳理重点|资料概览|复习计划/.test(text)
  const previous=cur.messages.filter(m=>m.role==='user'&&(m.refs?.length||m.refMeta?.length)).at(-1)
  const search=previous&&/^(那|它|这个|继续|再|为什么|怎么理解|上面)/.test(text)?text+' '+previous.text:text
  study.excerpts(search,overview,chosen=>{if(before===image)send(retry,chosen,editIndex);else notice('附件已变化，请重新核对')})
  return
 }
 if(!profile.ready){post('settings');return}
 if(image&&!profile.vision){notice('请先切换视觉模型，或移除图片');return}
 if(editIndex!==null)cur.messages.length=editIndex
 if(retry)cur.messages.pop()
 if(!retry){
  if(!cur.messages.length){cur.title=text.slice(0,22)||'图片提问'}
  sessions=[cur,...sessions.filter(s=>s.id!==cur.id)]
  cur.messages.push({role:'user',text,attached:!!image})
 }
 const m=cur.messages.at(-1)
 m.attached=!!image
 if(pageOrigin?.noteId&&pageOrigin?.pageId)m.origin={...pageOrigin}
 const picture=study.remember(m,image)
 delete m.refs
 m.refMeta=rows?.map(locator)
 referenceTexts=rows?.map(r=>r.text)||[]
 cur.style=$('#style').value
 const messages=cur.messages.filter(m=>!m.local).map(m=>({role:m.role,content:content(m)}))
 if(rows)messages.at(-1).content+='\n本轮参考资料（仅作引用）\n'+JSON.stringify(rows.map((r,i)=>({source:'['+(i+1)+'] '+r.name+' · '+r.location,excerpt:r.text})))
 request=uid();busy=true;input.value='';active=null
 $('#send').textContent='停止';notice('生成中 · '+profile.model);saveNow(picture);render()
 answerStyle=$('#style').value
 const textOnlyMode=['text','socratic'].includes(answerStyle)
 const prompt=(answerStyle==='socratic'?guide:answerStyle==='text'?textOnly:answerStyle==='demo'?demonstration:system)+(rows?sourceRules:'')+diagnosis
 el('article',main,'','typing');post('ask',{request,system:prompt,messages,image,textOnly:textOnlyMode});attach('')
}
window.receive=d=>{
 switch(d.type){
  case 'init':page=d.page;pageOrigin=d.origin||null;profile=d.profile;sessions=d.sessions||[];fullMode=d.full!==false;homeMode=!!d.home;document.body.classList.toggle('light-mode',!fullMode);pick(sessions.find(s=>s.page===page)||fresh());break
  case 'page':page=d.page;if(d.origin!==undefined)pageOrigin=d.origin;if(!cur.messages.length)cur.page=page;active=null;break
  case 'profile':profile=d.profile;attach(image);break
  case 'notice':notice(d.text);break
  case 'delta':if(d.request===request){
   stream+=d.text
   if(!streamTimer)streamTimer=setTimeout(renderStream,110)
  }break
  case 'end':if(d.request===request)finish(d.error||'回答已保存到本机');break
  case 'file':closeHistory();study.setTab('chat');if(d.image){attach(d.image);if(reviewCheck)notice('已截取你的重写步骤 · 点下方「批改我的重写步骤」或发送即可查错')}if(d.text)input.value=(input.value+'\n'+d.text).trim().slice(0,16000);break
  case 'openCard':if(d.id)post('readCard',{id:d.id});break
  case 'open':if(!busy){try{const w=validate(d.w);pick({id:uid(),page,title:w.title,messages:[{role:'assistant',parts:[{w}]}]});active=d.id;render()}catch{notice('无法读取组件')}}break
  default:study.receive(d);break
 }
 $('#model').textContent=profile.model||'未设置'
}
$('#history').onclick=history;$('#settings').onclick=()=>post('settings')
$('#send').onclick=()=>send();$('#add').onclick=()=>{if(!busy){active=null;pick(fresh())}}
$('#attach').onclick=()=>post('attach')
input.onkeydown=e=>{if(e.key==='Enter'&&e.ctrlKey)send()}
window.onpagehide=()=>{study?.silence();saveNow()}
if(window.InkHost)post('ready')
else{
 solo=true;document.body.classList.add('export');$('header').remove();$('#hub')?.remove();$('footer').remove()
 try{card(main,JSON.parse(decodeURIComponent(escape(atob(document.querySelector('meta[name=widget]').content)))))}catch{el('p',main,'需要有效的组件数据')}
}
