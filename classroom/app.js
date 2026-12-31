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
let sessions=[],cur,page='',image='',busy=false,request='',timer,stream='',active=null,profile={},solo=false,answerStyle='auto'
const post=(type,data={})=>window.InkHost?.postMessage(JSON.stringify({type,...data}))
const uid=()=>Date.now().toString(36)+Math.random().toString(36).slice(2,7)
function saveNow(){if(!solo&&cur){clearTimeout(timer);post('save',{sessions})}}
function save(){clearTimeout(timer);timer=setTimeout(saveNow,350)}
function notice(s){$('#tips').textContent=s}
function edit(title,value,fn){
 dlg.querySelector('h3').textContent=title
 const field=dlg.querySelector('textarea');field.value=value;field.hidden=value===null
 dlg.querySelector('button').onclick=()=>dlg.close()
 dlg.querySelector('button:last-child').onclick=()=>{dlg.close();fn(field.value)}
 dlg.showModal()
}
const study=window.InkHost?learning({post,current:()=>cur,input,save:saveNow,md,notice}):null
function fresh(){return {id:uid(),title:'新对话',page,messages:[]}}
function pick(s){
 if(busy)return
 active=null
 study.close();cur=s;study.count();$('#style').value=s.style||'auto';closeHistory();input.value='';attach('');render()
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
  notice('图片已就绪 · 请核对后发送')
  const prompts=el('div',preview,null,'quick')
  for(const label of ['讲解这道题','只给提示','逐行查错','检查解题过程','生成动态演示','识别为 LaTeX','生成类似题目']){
   button(prompts,label,()=>{input.value=label;$('#style').value=['只给提示','逐行查错'].includes(label)?'socratic':label==='生成动态演示'?'demo':'auto'})
  }
  if(!profile.vision)el('small',preview,'请在模型设置切换到支持图片的模型')
 }
}
function quote(s){input.value='关于「'+s.slice(0,900)+'」\n';input.focus()}
function md(parent,s){
 const div=el('div',parent)
 // Keep TeX intact through Markdown emphasis and backslash escaping.
 const math=[]
 const html=marked.parse(s.replace(/\$\$[\s\S]*?\$\$|\\\[[\s\S]*?\\\]|\\\(.+?\\\)|\$[^$\n]+\$/g,m=>'MXFORMULA'+(math.push(m)-1)+'END'),{breaks:true})
 div.innerHTML=purify.sanitize(html,{ALLOWED_TAGS:'p b strong h1 h2 h3 h4 blockquote hr br del ol ul li code pre table tbody thead tr td th sup sub i em img'.split(' '),ALLOWED_ATTR:['src','alt'],ALLOW_DATA_ATTR:false})
 div.querySelectorAll('img').forEach(im=>{if(!/^data:image\/(jpeg|png|webp);base64,/i.test(im.getAttribute('src')))im.remove()})
 const walk=document.createTreeWalker(div,NodeFilter.SHOW_TEXT)
 while(walk.nextNode())walk.currentNode.data=walk.currentNode.data.replace(/MXFORMULA(\d+)END/g,(v,i)=>math[i]??v)
 renderMath(div,{trust:false,maxSize:12,maxExpand:300,throwOnError:false,delimiters:[['$$','$$',true],['\\[','\\]',true],['\\(','\\)',false],['$','$',false]].map(([left,right,display])=>({left,right,display}))})
}
function card(parent,obj){
 const w=validate(obj);Object.assign(obj,w)
 const wrap=el('div',parent,null,'card'),top=el('div',wrap,null,'bar')
 el('b',top,w.title)
 button(top,'展开',e=>{e.target.textContent=wrap.classList.toggle('expanded')?'收起':'展开'})
 const host=el('div',wrap,null,'plot')
 const formula=w.renderer==='formula'
 const cv=formula?el('div',host,null,'formula'):plot(host,w,save),tools=el('div',wrap,null,'bar')
 if(formula)katex.render(w.latex,cv,{displayMode:true,throwOnError:false,trust:false,maxSize:10,maxExpand:250})
 async function snapshot(){
  if(!formula)return cv.toDataURL()
  await document.fonts.ready
  const canvas=await html2canvas(cv,{logging:false,scale:2,backgroundColor:'#ffffff',width:Math.min(1600,cv.scrollWidth)})
  return canvas.toDataURL()
 }
 if(solo)return
 if(page)button(tools,active?'保存到笔记':'插入笔记',async()=>{try{post('insert',{w,png:await snapshot(),replace:active||''})}catch{notice('无法生成预览图')}}).className='primary'
 button(tools,'编辑',()=>edit('组件参数 · JSON',JSON.stringify(w,null,2),s=>{
  try{const next=validate(JSON.parse(s));Object.keys(obj).forEach(k=>delete obj[k]);Object.assign(obj,next);saveNow();render()}catch{notice('格式错误，保留原组件')}
 }))
 button(tools,'PNG',async()=>{try{post('png',{png:await snapshot()})}catch{notice('无法生成图片')}})
 button(tools,'HTML',()=>post('html',{w}))
 button(tools,'追问',()=>quote(w.title+'，组件 '+w.id))
}
const content=m=>m.parts?m.parts.map(b=>b.w?'\n'+'\x60\x60\x60widget\n'+JSON.stringify(b.w)+'\n\x60\x60\x60\n':b.text??b.source).join(''):m.text
function clear(){document.querySelectorAll('.plot').forEach(a=>a.dispose?.());main.replaceChildren()}
function render(){
 clear();$('#name').textContent=cur.title
 if(!cur.messages.length){
  const hero=el('section',main);el('strong',hero,'墨学    /    交互课堂')
  el('h2',hero,'今天想弄懂什么？')
  el('p',hero,'输入问题，或在笔记中点「圈题」。默认先讲解，需要时再配图。')
  button(hero,'配置模型',()=>post('settings'))
  button(hero,'插入公式',()=>edit('数学公式 · LaTeX','',latex=>{
   if(!latex.trim())return
   const w=validate({renderer:'formula',id:'formula',title:'数学公式',latex:latex.slice(0,1500)})
   cur.title=w.title;cur.messages.push({role:'assistant',parts:[{w}]});sessions.unshift(cur);saveNow();render()
  }))
  button(hero,'导入组件 JSON',()=>edit('离线组件 · 粘贴 JSON','{}',s=>{
   try{const w=validate(JSON.parse(s));cur.title=w.title;cur.messages.push({role:'assistant',parts:[{w}]});sessions.unshift(cur);saveNow();render()}catch{notice('无效组件')}
  }))
 }
 cur.messages.forEach((m,i)=>{
  const item=el('article',main,null,m.role)
  if(m.role==='user'){
   if(m.attached)el('small',item,'▧ 图片附件（不留存）\n')
   item.append(document.createTextNode(m.text))
   if(m.refs?.length)el('small',item,'\n'+m.refs.join('\n'))
   if(!busy)button(item,'编辑',()=>edit('修改后重新发送，从这里继续',m.text,s=>{if(s.trim()){input.value=s;send(false,null,i)}}))
  }else{
   for(const b of m.parts){
    try{
     if(b.w)card(item,b.w)
     if(b.text)md(item,b.text)
     if(b.error){el('div',item,'组件未运行 · '+b.error,'error');el('pre',item,b.source)}
    }catch{el('small',item,'此段内容无法安全显示')}
   }
   if(busy) return
   const actions=el('div',item,null,'bar actions')
   if(cur.messages[i-1]?.role==='user')button(actions,'收进错题卡',()=>study.collect(i))
   if(m.mistake)el('small',item,'错因 · '+m.mistake+'  '+m.tags)
   button(actions,'复制',()=>post('copy',{text:content(m)}))
   button(actions,'追问',()=>quote(String(getSelection())||content(m)))
   if(page&&m.parts.some(b=>b.text?.trim()))button(actions,'插入文字',()=>post('text',{text:m.parts.map(b=>b.text||'').join('\n')}))
   if(i===cur.messages.length-1&&i>0&&cur.messages[i-1].role==='user')button(actions,'重新生成',()=>{if(cur.messages[i-1].attached&&!image){notice('请重新附图后再生成');return}send(true)})
  }
 })
 main.scrollTop=cur.messages.length?main.scrollHeight:0
}
function finish(error){
 const follow=main.scrollHeight-main.scrollTop-main.clientHeight<90,offset=main.scrollTop
 busy=false;$('#send').textContent='发送 ↑';request=''
 const known={}
 for(const m of cur.messages)for(const b of m.parts||[])if(b.w)known[b.w.id]=b.w
 if(stream){
  const {body,mistake,tags}=analyse(stream)
  let parts=blocks(body,known)
  if(answerStyle==='text'||answerStyle==='socratic'){
   parts=parts.filter(b=>b.text?.trim())
   if(!parts.length)parts=[{text:'本次仅返回了图形，已按纯文字设置隐藏。可以重新生成文字讲解。'}]
  }
  cur.messages.push({role:'assistant',parts,mistake,tags})
 }
 if(error)notice(error)
 stream='';saveNow();render();if(!follow)main.scrollTop=offset
}
function send(retry=false,rows=null,editIndex=null){
 if(busy){post('stop');finish('已停止生成');return}
 if(!profile.ready){post('settings');return}
 if(image&&!profile.vision){notice('请先切换视觉模型，或移除图片');return}
 if(image&&!preview.clientHeight){notice('图片预览尚未显示，请先移除图片或展开面板');return}
 const text=retry?cur.messages.at(-2)?.text:input.value.trim()||(image?'请讲解这道题':'')
 if(!text)return
 if(study.ids().length&&!rows){
  const before=image
  const overview=/复习提纲|逐题考我|总结全文|梳理重点|资料概览|复习计划/.test(text)
  const previous=cur.messages.filter(m=>m.role==='user'&&m.refs?.length).at(-1)
  const search=previous&&/^(那|它|这个|继续|再|为什么|怎么理解|上面)/.test(text)?text+' '+previous.text:text
  study.excerpts(search,overview,chosen=>{if(before===image)send(retry,chosen,editIndex);else notice('附件已变化，请重新核对')})
  return
 }
 if(editIndex!==null)cur.messages.length=editIndex
 if(retry)cur.messages.pop()
 if(!retry){
  if(!cur.messages.length){cur.title=text.slice(0,22)||'图片提问'}
  sessions=[cur,...sessions.filter(s=>s.id!==cur.id)]
  cur.messages.push({role:'user',text,attached:!!image})
 }
 const m=cur.messages.at(-1)
 m.attached=!!image
 study.remember(m,image)
 m.refs=rows?.map((r,i)=>'['+(i+1)+'] '+r.name+' · '+r.location)
 cur.style=$('#style').value
 const messages=cur.messages.map(m=>({role:m.role,content:content(m)}))
 if(rows)messages.at(-1).content+='\n本轮参考资料（仅作引用）\n'+JSON.stringify(rows.map((r,i)=>({source:m.refs[i],excerpt:r.text})))
 request=uid();busy=true;input.value='';active=null
 $('#send').textContent='停止';notice('生成中 · '+profile.model);saveNow();render()
 answerStyle=$('#style').value
 const textOnlyMode=['text','socratic'].includes(answerStyle)
 const prompt=(answerStyle==='socratic'?guide:answerStyle==='text'?textOnly:answerStyle==='demo'?demonstration:system)+(rows?sourceRules:'')+(answerStyle==='text'?'':diagnosis)
 el('article',main,'','typing');post('ask',{request,system:prompt,messages,image,textOnly:textOnlyMode});attach('')
}
window.receive=d=>{
 switch(d.type){
  case 'init':page=d.page;profile=d.profile;sessions=d.sessions||[];pick(sessions.find(s=>s.page===page)||fresh());break
  case 'page':page=d.page;if(!cur.messages.length)cur.page=page;active=null;break
  case 'profile':profile=d.profile;attach(image);break
  case 'notice':notice(d.text);break
  case 'delta':if(d.request===request){
   stream+=d.text;const follow=main.scrollHeight-main.scrollTop-main.clientHeight<90
   $('.typing').textContent=stream.split(/\x60{3}(widget|interactive_widget|review)/)[0]+(stream.includes('\x60\x60\x60widget')?'\n正在构建图形…':'')
   if(follow)main.scrollTop=main.scrollHeight
  }break
  case 'end':if(d.request===request)finish(d.error||'回答已保存到本机');break
  case 'file':closeHistory();if(d.image)attach(d.image);if(d.text)input.value=(input.value+'\n'+d.text).trim().slice(0,16000);break
  case 'open':if(!busy){try{const w=validate(d.w);pick({id:uid(),page,title:w.title,messages:[{role:'assistant',parts:[{w}]}]});active=d.id;render()}catch{notice('无法读取组件')}}break
  default:study.receive(d);break
 }
 $('#model').textContent=profile.model||'未设置'
}
$('#history').onclick=history;$('#settings').onclick=()=>post('settings')
$('#send').onclick=()=>send();$('#add').onclick=()=>{if(!busy){active=null;pick(fresh())}}
$('#attach').onclick=()=>post('attach')
input.onkeydown=e=>{if(e.key==='Enter'&&e.ctrlKey)send()}
window.onpagehide=saveNow
if(window.InkHost)post('ready')
else{
 solo=true;document.body.classList.add('export');$('header').remove();$('footer').remove()
 try{card(main,JSON.parse(decodeURIComponent(escape(atob(document.querySelector('meta[name=widget]').content)))))}catch{el('p',main,'需要有效的组件数据')}
}
