import {analyse,correctionIntent} from './learning.js'
assert.ok(correctionIntent({text:'逐行查错',guided:true}))
assert.ok(correctionIntent({text:'检查解题过程',guided:false}))
assert.ok(!correctionIntent({text:'只给提示',guided:true}))
assert.ok(!correctionIntent({text:'只给下一步提示，不要批改',guided:true}))
assert.ok(!correctionIntent({text:'讲解这道题'}))
{
 const r={question:'求最小值',problemType:'二次式',mistake:'配方时漏减25',tags:['配方法'],verdict:'error',observed:'(x-5)^2+9',fix:'(x-5)^2-16',method:'配方法'}
 const parsed=analyse('核对常数项。\n\x60\x60\x60review\n'+JSON.stringify(r)+'\n\x60\x60\x60')
 assert.equal(parsed.body.trim(),'核对常数项。')
 assert.deepEqual(parsed.photoReview,{verdict:r.verdict,observed:r.observed,fix:r.fix,method:r.method})
 assert.equal(analyse('只有一道题。\nreview\n{"mistake":"粗心"}').photoReview.verdict,'')
}
for (const suffix of ['review\n{"question":"复合函数","problemType":"求导","mistake":"漏因子"}','\x60\x60\x60 Review \n{"mistake":"漏因子"}\x60\x60\x60','\x60\x60\x60json\n{"question":"复合函数","problemType":"求导","mistake":"漏因子","tags":[]}\x60\x60\x60']){
 const {body,mistake}=analyse('先求内层导数。\n'+suffix)
 assert.equal(body.trim(),'先求内层导数。')
 assert.equal(mistake,'漏因子')
}
assert.equal(analyse('保留文字\nreview\n{"mistake":"').body.trim(),'保留文字')
import {parsePodcast,locator} from './studio.js'
import {chromium} from 'playwright-core'
import {parse,validate,blocks,response} from './protocol.js'
import assert from 'node:assert/strict'
import fs from 'node:fs'
assert.equal(parse('-2^2+cos(pi)')({}),-5)
for(const bad of ['document.cookie','fetch(1)','constructor(2)','2+','cos(0);1','a[4]'])assert.throws(()=>parse(bad))
assert.throws(()=>validate({renderer:'polar',expression:'a+1',controls:[{id:'a',min:1,max:0}]}))
assert.ok(Math.abs(response({kp:3,ki:2,kd:1,mass:1,damping:1,stiffness:1}).error)<.01)
const map={renderer:'mindmap',root:'控制',branches:[{title:'闭环',items:['反馈']}]}
assert.equal(validate({...map,history:'private'}).history,undefined)
assert.equal(validate({patch:'plot',state:{focus:1}},{plot:validate(map)}).state.focus,1)
for(const bad of [{root:''},{branches:[]},{branches:[{title:'x',items:[{}]}]},{state:{focus:2}},{branches:Array(13).fill(map.branches[0])}])assert.throws(()=>validate({...map,...bad}))
assert.deepEqual(parsePodcast('主播 A：温度 [1]\n旁白：跳过\n导师 B: 热量'),[{line:'温度 [1]',tutor:false},{line:'热量',tutor:true}])
const html=fs.readFileSync('../apps/mobile/androidApp/src/main/assets/classroom/index.html','utf8')
const browser=await chromium.launch({executablePath:process.env.CHROME||'C:/Program Files/Google/Chrome/Application/chrome.exe',headless:true})
const page=await browser.newPage({viewport:{width:440,height:880},hasTouch:true})
const errors=[]
page.on('pageerror',e=>errors.push(e.message))
page.on('console',m=>{if(m.type()==='error')console.log(m.text().slice(0,125))})
const samples=[{renderer:'polar',expression:'a*(1+cos(theta))',controls:[{id:'a',min:.1,max:4,value:1,step:.1}]},{renderer:'integral',expression:'x^2',from:0,to:1},{renderer:'pid'},{renderer:'matrix'},{renderer:'surface',expression:'x*y'},{renderer:'washer',expression:'sqrt(x)',inner:'x/3'},{renderer:'parametric',expression:'sin(t)',xExpr:'cos(t)'},{renderer:'function',expression:'exp(-x^2)'},{renderer:'steps',steps:['A','B']},{renderer:'chart',data:[1,3,2]},{renderer:'geometry',points:[[0,0],[1,2]]},{renderer:'custom',js:'return [["text",20,40,"t="+t.toFixed(1)]]',animate:true}]
try{
 await page.evaluate(()=>{window.InkHost={postMessage:s=>{let d=JSON.parse(s);window[d.type+'Packet']=d}}})
 await page.setContent(html)
 await page.evaluate(()=>receive({type:'init',sessions:[],page:'1',profile:{model:'TEST',ready:true}}))
 async function chat(answer){
  await page.fill('#composer textarea','test')
  await page.click('#send')
  await page.evaluate(s=>{const request=askPacket.request;for(let i=0;i<s.length;i+=15)receive({type:'delta',text:s.slice(i,i+15),request});receive({type:'end',request})},answer)
 }
 await chat('**验证** $x^2$ <script>window.bad=1</script>\n'+samples.map((w,i)=>'\x60\x60\x60widget\n'+JSON.stringify({...w,id:'w'+i})+'\n\x60\x60\x60').join('\n'))
 await page.waitForTimeout(500)
 const out=await page.locator('output').allTextContents()
 console.log(out,errors)
 assert.equal(out.length,12);assert.match(out[1],/积分 ≈ 0.3333/);assert.match(out[11],/t = /)
 // Static function & surface have zero redundant time/speed/play clutter.
 assert.equal(await page.locator('.card').nth(7).locator('input[type=range]').count(),0)
 assert.equal(await page.locator('.card').nth(4).locator('input[type=range]').count(),0)
 // Capture shaded 3D saddle surface & verify streaming live KaTeX + widget skeleton
 await page.locator('.card').nth(4).screenshot({path:'../.work/ui-surface-3d.png'})
 await page.fill('#composer textarea','流式测试')
 await page.click('#send')
 await page.evaluate(()=>{const r=askPacket.request;receive({type:'delta',request:r,text:'公式 $\\int_0^1 x^2 dx = \\frac{1}{3}$\n\x60\x60\x60widget\n{"renderer":"polar"'})})
 await page.waitForTimeout(180)
 assert.ok(await page.locator('.typing .katex').count()>=1)
 assert.ok(await page.locator('.typing .widget-skeleton').isVisible())
 await page.evaluate(()=>{receive({type:'end',request:askPacket.request})})
 // Custom ellipsoid slice with only z slider: uses ellipse/poly primitives, no blank HTML header, no t(s) or speed slider.
 await page.evaluate(()=>receive({type:'open',id:'ell',w:{
  renderer:'custom',title:'椭球截面与体积（拖动 z 改变截面）',
  controls:[{id:'z',label:'截面高度 z',min:-1,max:1,value:-0.35,step:0.05}],
  js:`const r=Math.sqrt(Math.max(0,1-p.z*p.z)),cy=170-p.z*95,ops=[["ellipse",300,170,180,105,0,"#94a3b8","rgba(37,99,235,0.06)"]];
   for(let k=-0.8;k<=0.85;k+=0.4){const rk=Math.sqrt(Math.max(0,1-k*k));ops.push(["ellipse",300,170-k*95,180*rk,48*rk,0,"#cbd5e1",""])}
   ops.push(["ellipse",300,cy,180*r,48*r,0,"#2563eb","rgba(37,99,235,0.22)"],["text",20,30,"截面面积 S(z) = πab(1-z²)"]);
   return ops`
 }}))
 await page.waitForTimeout(350)
 assert.match(await page.locator('output').textContent(),/截面高度 z = -0.35/)
 assert.equal(await page.locator('.card input[type=range]').count(),1)
 assert.equal(await page.locator('.card .stage > div').count(),0)
 await page.locator('.card').first().screenshot({path:'../.work/ui-ellipsoid.png'})
 // Re-init chat for remaining patch test
 await page.evaluate(()=>receive({type:'init',sessions:[],page:'1',profile:{model:'TEST',ready:true}}))
 await chat('**验证** $x^2$ <script>window.bad=1</script>\n'+samples.map((w,i)=>'\x60\x60\x60widget\n'+JSON.stringify({...w,id:'w'+i})+'\n\x60\x60\x60').join('\n'))
 await page.waitForTimeout(450)
 assert.equal(await page.locator('.katex').count(),1)
 assert.equal(await page.evaluate(()=>window.bad),undefined)
 await page.locator('input').first().fill('1.5')
 await page.getByText('播放',{exact:true}).first().click();await page.waitForTimeout(180);await page.getByText('暂停',{exact:true}).first().click()
 await page.locator('.card').first().screenshot({path:'../.work/plot.png'})
 await chat('{"patch":"w0","expression":"a*cos(3*theta)"}')
 assert.equal(await page.evaluate(()=>savePacket.sessions[0].messages.at(-1).parts[0].w.state.a),1.5)
 await page.evaluate(()=>receive({type:'init',page:'1',sessions:savePacket.sessions,profile:{}}))
 assert.equal(await page.locator('canvas').count(),13)
 for(const js of ['while(true){}','return fetch("https://example.invalid")','return InkHost.postMessage("x")','return document.body']){
  await page.evaluate(js=>receive({type:'open',id:'x',w:{renderer:'custom',js}}),js)
  await page.waitForTimeout(480);assert.match(await page.locator('output').textContent(),/停止/)
 }
 await page.evaluate(()=>receive({type:'open',id:'x',w:{renderer:'formula',latex:'x^2+y^2'}}))
 await page.locator('.card .primary').click()
 await page.waitForTimeout(650)
 assert.ok(await page.evaluate(()=>window.insertPacket?.png?.startsWith('data:image/png')))
 await page.setViewportSize({width:280,height:610})
 const threads=Array.from({length:18},(_,i)=>({id:'session'+i,title:'第'+i+'组 · '+('积分与极限'.repeat(9)),page:'p1',messages:[{role:'user',text:'题目'+i}]}))
 await page.evaluate(sessions=>receive({type:'init',sessions,page:'p1',profile:{ready:true,vision:true}}),threads)
 await page.click('#history')
 assert.equal(await page.locator('.thread').count(),18)
 assert.ok(await page.evaluate(()=>document.querySelector('.threads').scrollWidth<=document.querySelector('.threads').clientWidth))
 await page.fill('aside input','第12组')
 await page.click('.thread button:nth-child(2)')
 await page.fill('dialog textarea','第12组 · 修改后')
 await page.click('dialog button:last-child')
 await page.click('.thread button:first-child')
 assert.match(await page.locator('#name').textContent(),/修改后/)
 await page.click('#history');await page.click('.thread button:last-child >> nth=0');await page.click('dialog button:last-child')
 assert.equal(await page.locator('.thread').count(),17)
 await page.click('aside .bar button:last-child')
 await page.fill('#composer textarea','未发送的内容')
 await page.evaluate(()=>receive({type:'page',page:'p2'}))
 assert.equal(await page.inputValue('#composer textarea'),'未发送的内容')
 assert.match(await page.locator('#name').textContent(),/修改后/)
 await page.selectOption('#style','text')
 await chat('文字答案\n\x60\x60\x60widget\n{"renderer":"polar","expression":"2"}\n\x60\x60\x60')
 assert.ok(await page.evaluate(()=>askPacket.textOnly&&!askPacket.system.includes('renderer')))
 assert.equal(await page.locator('.card').count(),0)
 await page.selectOption('#style','demo')
 await chat('\x60\x60\x60widget\n{"renderer":"integral","expression":"x^2"}\n\x60\x60\x60\n'+'用于滚动测试的正文。'.repeat(120))
 assert.match(await page.evaluate(()=>askPacket.system),/用户选择了动态演示/)
 await page.evaluate(()=>document.querySelector('canvas').scrollIntoView({block:'center'}))
 const start=await page.evaluate(()=>document.querySelector('main').scrollTop)
 const cv=await page.locator('canvas').boundingBox()
 const session=await page.context().newCDPSession(page)
 const touch=(type,y)=>session.send('Input.dispatchTouchEvent',{type,touchPoints:y==null?[]:[{x:cv.x+cv.width/2,y}]})
 const y=cv.y+cv.height*.7
 const value=await page.locator('output').textContent()
 await touch('touchStart',y)
 for(let i=1;i<=8;i++)await touch('touchMove',y-12*i)
 await touch('touchEnd');await page.waitForTimeout(150)
 assert.ok(await page.evaluate(()=>document.querySelector('main').scrollTop)>start+30)
 assert.equal(await page.locator('output').textContent(),value)
 await page.evaluate(()=>receive({type:'file',image:document.querySelector('canvas').toDataURL()}))
 assert.ok(await page.locator('#preview img').isVisible())
 await page.click('#preview img')
 await page.click('.inspect img')
 assert.ok(await page.locator('.inspect .actual img').isVisible())
 await page.click('.inspect button')
 await page.getByText('移除图片',{exact:true}).click()
 assert.equal(await page.locator('#preview img').count(),0)
 console.log('PASS: narrow history, page changes, text/demo selection, touch scrolling over graph')
 await page.click('#add')
 await page.evaluate(()=>receive({type:'sources',selectedIds:['a','b'],message:'已导入 2 份',docs:[{id:'a',name:'高数.pdf'},{id:'b',name:'课件.pptx'}]}))
 assert.equal(await page.locator('#pane-sources .documents :checked').count(),2)
 assert.ok(await page.locator('#pane-sources .documents').evaluate(d=>d.clientHeight>50))
 assert.deepEqual(await page.evaluate(()=>savePacket.sessions[0].sources),['a','b'])
 await page.locator('#pane-sources input[type=checkbox]').last().uncheck()
 await page.click('#tab-chat')
 await page.selectOption('#style','socratic')
 await page.fill('#composer textarea','积分怎么做')
 const old=await page.evaluate(()=>askPacket.request)
 await page.click('#send')
 assert.deepEqual(await page.evaluate(()=>retrievePacket.ids),['a'])
 await page.evaluate(()=>receive({type:'matches',ticket:retrievePacket.ticket,rows:[
  {name:'高数.pdf',location:'第 9 页',text:'测试片段A'},
  {name:'高数.pdf',location:'第 12 页',text:'测试片段B'}]}))
 assert.equal(await page.evaluate(()=>askPacket.request),old)
 await page.locator('.library input[type=checkbox]').last().uncheck()
 await page.getByText('引用并发送',{exact:true}).click()
 const ask=await page.evaluate(()=>askPacket)
 assert.equal(ask.textOnly,true)
 assert.match(ask.system,/苏格拉底/)
 assert.match(ask.messages.at(-1).content,/第 9 页.*测试片段A/)
 assert.doesNotMatch(JSON.stringify(ask),/测试片段B/)
 await page.evaluate(()=>{const request=askPacket.request
  receive({type:'delta',request,text:'第二步请检查符号。测试片段A [1]\n\x60\x60\x60review\n{"mistake":"漏掉负号","tags":["积分"]}\n\x60\x60\x60'})
  receive({type:'end',request})})
 assert.doesNotMatch(await page.evaluate(()=>JSON.stringify(savePacket)),/测试片段/)
 assert.equal(await page.locator('.assistant .cite').count(),1)
 await page.getByText('收进错题卡').click()
 await page.getByText('保存错题卡').click()
 assert.equal(await page.evaluate(()=>collectPacket.card.mistake),'漏掉负号')
 await page.evaluate(()=>receive({type:'review',id:'card1',card:collectPacket.card}))
 assert.doesNotMatch(await page.locator('#pane-deck').textContent(),/漏掉负号/)
 assert.equal(await page.locator('#pane-deck textarea').count(),0)
 await page.getByText('显示答案').click()
 assert.match(await page.locator('#pane-deck').textContent(),/漏掉负号/)
 await page.getByText('已吃透',{exact:true}).click()
 assert.equal(await page.evaluate(()=>gradePacket.grade),'Good')
 await page.click('#tab-chat')
 await page.click('#add')
 await chat('普通对话')
 assert.doesNotMatch(await page.evaluate(()=>JSON.stringify(askPacket)),/测试片段|高数.pdf/)
 console.log('PASS: per-chat selection, excerpt consent, guide, review, grade')

 await page.click('#add')
 {
 page.setDefaultTimeout(4000)
 const docs=[{id:'f',name:'讲义.pdf',kind:'file'},{id:'n',name:'笔记本',kind:'note',refId:'book'}]
 const rows=[
  {docId:'f',kind:'file',name:'讲义.pdf',location:'第 7 页',text:'唯一原文甲是指角频率。关系式 ω=2πf。'},
  {docId:'n',kind:'note',noteId:'book',pageId:'p2',pageIndex:1,name:'笔记本',location:'第 2 页',text:'唯一原文乙是指平均速度。'}
 ]
 const show=()=>page.evaluate(docs=>receive({type:'sources',openSources:true,docs,spaces:[{id:'s',name:'物理',ids:['f','n']}]}),docs)
 const click=t=>page.getByRole('button',{name:t,exact:true}).last().click({timeout:3000})
 const match=()=>page.evaluate(rows=>receive({type:'matches',ticket:retrievePacket.ticket,rows}),rows)
 const replied=()=>page.evaluate(rows=>receive({type:'passages',ticket:readPassagePacket.ticket,rows:[rows[1]]}),rows)
 const last=await page.evaluate(()=>askPacket.request)
 await page.evaluate(()=>receive({type:'profile',profile:{ready:false}}))
 await show();await click('物理 · 2')
 assert.equal(await page.locator('#pane-sources :checked').count(),2)
 await click('保存为空间');await page.fill('.library input','大学物理');await click('保存当前 2 份')
 assert.deepEqual(await page.evaluate(()=>saveSpacePacket.ids),['f','n'])
 await show();await click('×');await click('删除空间')
 assert.equal(await page.evaluate(()=>dropSpacePacket.id),'s')
 await show();await click('打开写')
 assert.equal(await page.evaluate(()=>openNotePacket.id),'book')
 // File source rows expose 打开手写 right before 移除, forwarding bound or legacy metadata
 await page.evaluate(()=>receive({
  type:'sources',openSources:true,
  docs:[
   {id:'f-bound',name:'线代-2024.pdf',kind:'file',refId:'nb-bound',pages:6},
   {id:'f-legacy',name:'习概提纲.pdf',kind:'file',refId:'',pages:15},
   {id:'n',name:'笔记本',kind:'note',refId:'book',pages:2}
  ],
  spaces:[]
 }))
 const firstBtns=await page.locator('#pane-sources .doc-row').first().locator('button').allTextContents()
 assert.deepEqual(firstBtns,['打开手写','移除'])
 await page.locator('#pane-sources .doc-row').nth(0).getByRole('button',{name:'打开手写',exact:true}).click()
 assert.deepEqual(await page.evaluate(()=>openNotePacket),{type:'openNote',id:'nb-bound',docId:'f-bound',name:'线代-2024.pdf'})
 await page.locator('#pane-sources .doc-row').nth(1).getByRole('button',{name:'打开手写',exact:true}).click()
 assert.deepEqual(await page.evaluate(()=>openNotePacket),{type:'openNote',id:'',docId:'f-legacy',name:'习概提纲.pdf'})
 // Deduplication remap preserves user selection when duplicate copies merge into keeper
 await page.evaluate(()=>receive({
  type:'sources',openSources:true,selectedIds:['dup-2'],
  docs:[{id:'dup-2',name:'习概提纲.pdf',kind:'file',refId:'',pages:15}],spaces:[]
 }))
 await page.evaluate(()=>receive({
  type:'sources',openSources:true,remapped:{'dup-2':'keep-1'},
  docs:[{id:'keep-1',name:'习概提纲.pdf',kind:'file',refId:'nb-xigai',pages:15}],spaces:[]
 }))
 assert.deepEqual(await page.evaluate(()=>savePacket.sessions[0].sources),['keep-1'])
 assert.equal(await page.locator('#pane-sources .doc-row input[type=checkbox]:checked').count(),1)
 await show();await click('物理 · 2')
 await show();await click('同步')
 assert.equal(await page.evaluate(()=>syncNotePacket.id),'book')
 await page.evaluate(()=>receive({type:'importProgress',text:'本机识别笔记第 1 / 2 页'}))
 assert.match(await page.locator('.library .feedback').textContent(),/识别笔记/)
 await show()
 await click('＋ 关联我的笔记')
 await page.evaluate(()=>receive({type:'notes',books:[{id:'book',name:'笔记本',pages:2}]}))
 await click('同步并关联')
 assert.equal(await page.evaluate(()=>syncNotePacket.select),true)
 await page.evaluate(()=>receive({type:'libraryError',text:'这本笔记还是空的。'}))
 assert.match(await page.locator('.library').textContent(),/还是空的/)
 await click('返回来源')
 async function studio(name){
  await show();await page.click('#tab-studio')
  await page.locator('#pane-studio .studio-pill',{hasText:name}).click()
  await match()
  assert.equal(await page.locator('.library b').first().textContent(),'核对本轮引用')
  await click('确认生成 · '+name)
  assert.equal(await page.evaluate(()=>askPacket.request),last)
  assert.doesNotMatch(await page.evaluate(()=>JSON.stringify(savePacket)),/唯一原文/)
 }
 await studio('学习指南')
 const meta=await page.evaluate(()=>savePacket.sessions[0].messages[0].refMeta[1])
 assert.deepEqual(meta,locator(rows[1]))
 assert.equal('text' in meta,false)
 await click('插入文字')
 assert.match(await page.evaluate(()=>textPacket.text),/唯一原文/)
 await page.locator('.assistant .cite').last().click()
 assert.equal(await page.evaluate(()=>readPassagePacket.docId),'n')
 await replied()
 assert.match(await page.locator('.library').textContent(),/唯一原文乙/)
 await click('跳到笔记这一页')
 assert.equal(await page.evaluate(()=>jumpPassagePacket.pageId),'p2')
 await page.locator('.refs button').last().click();await replied();await click('追问这段内容')
 await page.fill('#composer textarea','为什么');await page.click('#send')
 assert.deepEqual(await page.evaluate(()=>restorePassagesPacket.refs),[meta])
 await page.evaluate(rows=>receive({type:'passages',ticket:restorePassagesPacket.ticket,rows:[rows[1]]}),rows)
 await click('本机整理')
 await studio('知识导图')
 const cv=page.locator('canvas.map')
 assert.ok(await cv.evaluate(c=>c.width>100&&c.toDataURL().length>3000))
 await page.locator('.plot input[type=range]').fill('2')
 await cv.evaluate(c=>{
  const box=c.getBoundingClientRect()
  window.mid=[box.x+box.width/2,box.y+box.height/2]
 })
 const [x,y]=await page.evaluate(()=>mid)
 await page.mouse.move(x,y);await page.mouse.down();await page.mouse.move(x-30,y);await page.mouse.up()
 await click('插入笔记')
 const inserted=await page.evaluate(()=>insertPacket.w)
 assert.equal(inserted.state.focus,2)
 assert.ok(inserted.state.panX<0)
 await click('HTML');await click('PNG')
 assert.deepEqual(await page.evaluate(()=>htmlPacket.w),inserted)
 const solo=await browser.newPage({offline:true})
 const encoded=Buffer.from(JSON.stringify(inserted)).toString('base64')
 const sent=[]
 solo.on('request',r=>sent.push(r.resourceType()))
 await solo.setContent(html.replace('</head>','<meta name="widget" content="'+encoded+'"></head>'))
 assert.equal(await solo.locator('canvas.map').count(),1)
 assert.equal(await solo.locator('header,footer,article').count(),0)
 assert.deepEqual(sent,[])
 await solo.close()
 assert.match(await page.evaluate(()=>pngPacket.png),/^data:image\/png/)
 await page.waitForTimeout(400)
 assert.equal(await page.evaluate(()=>savePacket.sessions[0].messages.at(-1).state.focus),2)
 const restored=await page.evaluate(()=>savePacket.sessions)
 assert.doesNotMatch(JSON.stringify(restored),/唯一原文/)
 await page.evaluate(sessions=>receive({type:'init',sessions,page:sessions[0].page,profile:{ready:false}}),restored)
 await click('从本机资料重新整理')
 await page.evaluate(rows=>receive({type:'passages',ticket:restorePassagesPacket.ticket,rows}),rows)
 assert.equal(await page.locator('.plot input[type=range]').inputValue(),'2')
 await studio('专题测验')
 assert.equal(await page.inputValue('#style'),'socratic')
 await click('给个提示');await click('看原文答案');await click('收进错题卡')
 await click('保存错题卡')
 assert.equal(await page.evaluate(()=>collectPacket.card.answer),'关系式 ω=2πf。 [1]')
 await page.locator('.library button').first().click();await click('下一题')
 await studio('双人复习播客')
 await click('播放')
 const a=await page.evaluate(()=>speakPacket)
 assert.equal(a.tutor,false)
 await page.evaluate(()=>receive({type:'speechEnd',ticket:speakPacket.ticket}))
 assert.equal(await page.evaluate(()=>speakPacket.tutor),true)
 await click('暂停');await click('上一段');await click('1.0x');await click('播放')
 assert.equal(await page.evaluate(()=>speakPacket.speed),1.25)
 await click('下一段');await click('1.25x')
 assert.equal(await page.evaluate(()=>speakPacket.speed),1.5)
 await click('停止')
 assert.equal(await page.evaluate(()=>silencePacket.type),'silence')
 assert.equal(await page.evaluate(()=>askPacket.request),last)
 assert.doesNotMatch(await page.evaluate(()=>JSON.stringify(savePacket)),/唯一原文/)
 await page.evaluate(w=>receive({type:'open',id:'map',w}),inserted)
 assert.equal(await page.locator('.plot input[type=range]').inputValue(),'2')
 console.log('PASS: offline studio, citations, spaces, privacy, quiz, map gestures, export, restoration, speech controls')
 }
 {
  const init={type:'init',sessions:[],page:'scan',profile:{ready:true,vision:true}}
  await page.evaluate(init=>{
   receive(init)
   window.asks=0
   const send=InkHost.postMessage
   InkHost.postMessage=s=>{if(JSON.parse(s).type==='ask')asks++;send(s)}
   const cv=document.createElement('canvas')
   cv.getContext('2d').fillText('x+4=7',10,20)
   receive({type:'file',image:cv.toDataURL('image/jpeg')})
  },init)
  const click=name=>page.getByText(name,{exact:true}).last().click()
  await page.waitForFunction(()=>document.querySelector('#preview img')?.naturalWidth)
  await click('只给提示')
  assert.equal(await page.evaluate(()=>asks),1)
  assert.equal(await page.evaluate(()=>askPacket.messages.at(-1).content),'只给提示')
  assert.match(await page.evaluate(()=>askPacket.system),/苏格拉底/)
  const pic=await page.evaluate(()=>savePacket.picture)
  assert.match(pic.id,/^[0-9a-f]{32}$/)
  assert.match(pic.src,/^data:image\/jpeg/)
  await page.evaluate(()=>{
   const request=askPacket.request
   receive({type:'delta',request,text:'请检查移项。\n\x60\x60\x60review\n{"question":"求 x+4=7 的解","problemType":"解方程","tags":["移项"],"mistake":"移项没有变号"}\n\x60\x60\x60'})
   receive({type:'end',request})
  })
  const sessions=await page.evaluate(()=>savePacket.sessions)
  assert.doesNotMatch(JSON.stringify(sessions),/base64/)
  // Reload from a serialized session. The in-memory picture map no longer has this object.
  await page.evaluate(d=>receive(d),{...init,sessions})
  await click('收进错题卡')
  assert.equal(await page.evaluate(()=>readPicturePacket.id),pic.id)
  await page.evaluate(p=>receive({type:'picture',...p}),pic)
  assert.ok(await page.locator('.library img').isVisible())
  assert.ok(await page.locator('.library img').evaluate(img=>img.clientHeight>20))
  await click('保存错题卡')
  await page.waitForFunction(()=>collectPacket.card.images.length===1)
  const saved=await page.evaluate(()=>collectPacket.card)
  assert.equal(saved.question,'求 x+4=7 的解')
  assert.equal(saved.images[0].back,false)
  assert.equal(saved.problemType,'解方程')
  assert.equal(saved.tags,'移项')
  assert.equal(saved.mistake,'移项没有变号')
  await page.evaluate(card=>receive({type:'review',id:'saved',card}),saved)
  assert.ok(await page.locator('#pane-deck img').isVisible())
  assert.doesNotMatch(await page.locator('#pane-deck').textContent(),/移项没有变号/)
  await click('显示答案')
  assert.match(await page.locator('#pane-deck').textContent(),/移项没有变号/)
  assert.equal(await page.evaluate(()=>asks),1)
  await page.click('#tab-chat')
  await page.evaluate(p=>receive({type:'file',image:p.src}),pic)
  await click('逐行查错')
  assert.equal(await page.evaluate(()=>asks),2)
  await page.evaluate(()=>{
   const request=askPacket.request
   receive({type:'delta',request,text:'**错因**：符号方向错了\n知识点：不等式、负数'})
   receive({type:'end',request})
  })
  await click('收进错题卡')
  await click('保存错题卡')
  await page.waitForFunction(()=>collectPacket.card.mistake==='符号方向错了')
  assert.equal(await page.evaluate(()=>collectPacket.card.question),'看图作答')
  assert.equal(await page.evaluate(()=>collectPacket.card.tags),'不等式 · 负数')
  assert.equal(await page.evaluate(()=>collectPacket.card.images[0].back),false)
  console.log('PASS: one-tap question image, history reload, visible front, diagnosis and plain text fallback')
 }
 {
  // Lightweight note split mode hides Sources and Studio, keeps chat + error deck.
  await page.evaluate(()=>receive({type:'init',sessions:[],page:'note1',origin:{noteId:'book1',noteName:'高数草稿本',pageId:'note1',pageIndex:5},full:false,home:false,profile:{ready:true,vision:true}}))
  assert.equal(await page.locator('#tab-sources').isVisible(),false)
  assert.equal(await page.locator('#tab-studio').isVisible(),false)
  assert.equal(await page.locator('#tab-chat').isVisible(),true)
  assert.equal(await page.locator('#tab-deck').isVisible(),true)
  // Collect error card preserves note origin link and jumps back to exact pageId
  await page.fill('#composer textarea','这道积分题怎么算')
  await page.click('#send')
  await page.evaluate(()=>{const r=askPacket.request;receive({type:'delta',request:r,text:'面积公式为 $\\frac{1}{2}\\int_0^{2\\pi} r^2 d\\theta$'});receive({type:'end',request:r})})
  await page.getByText('收进错题卡').click()
  assert.match(await page.locator('.library').textContent(),/高数草稿本 · 第 6 页/)
  await page.getByText('保存错题卡').click()
  assert.deepEqual(await page.evaluate(()=>collectPacket.card.origin),{noteId:'book1',noteName:'高数草稿本',pageId:'note1',pageIndex:5})
  // Math normalization in deck list & review (including corrupted JSON control chars and bare LaTeX with subscripts)
  await page.evaluate(()=>receive({type:'deck',cards:[{id:'m1',title:'求 \\frac{1}{2}\\int_0^{2\\pi}(1+\\cos\\theta)^2 d\\theta',tags:'高数',days:0}]}))
  assert.ok(await page.locator('#pane-deck .topic .katex-html').count()>=1)
  assert.doesNotMatch(await page.locator('#pane-deck .topic .katex-html').first().textContent(),/\\int/)
  await page.evaluate(origin=>receive({type:'review',id:'m1',card:{question:'求 \frac{1}{2}\\int_0^1 \\theta dx',mistake:'漏系数',tags:'高数',answer:'答案 \\frac{3\\pi}{2}',origin,images:[],widgets:[]}}),await page.evaluate(()=>collectPacket.card.origin))
  assert.ok(await page.locator('#pane-deck .review-box .katex').count()>=1)
  assert.equal(await page.locator('#pane-deck textarea').count(),0)
  await page.locator('#pane-deck .origin-link').click()
  assert.deepEqual(await page.evaluate(()=>openNotePacket),{type:'openNote',id:'book1',pageId:'note1',cardId:'m1'})
  // Guided solving from card
  const beforeGuide=await page.evaluate(()=>askPacket?.request||'')
  await page.getByText('引导做题',{exact:true}).click()
  assert.notEqual(await page.evaluate(()=>askPacket.request),beforeGuide)
  assert.match(await page.evaluate(()=>askPacket.system),/苏格拉底/)
  await page.evaluate(()=>receive({type:'end',request:askPacket.request}))
  // Check handwritten rewrite via lasso capture
  await page.evaluate(()=>receive({type:'review',id:'m1',card:{question:'求积分',mistake:'漏系数',tags:'高数',answer:'3pi/2',images:[],widgets:[]}}))
  await page.getByText('✎ 圈画批改重写',{exact:true}).click()
  assert.equal(await page.evaluate(()=>captureCheckPacket.type),'captureCheck')
  await page.evaluate(()=>{
   const cv=document.createElement('canvas');cv.getContext('2d').fillText('step',5,15)
   receive({type:'file',captureId:'rewrite-original',image:cv.toDataURL('image/jpeg')})
  })
  await page.waitForFunction(()=>document.querySelector('#preview img')?.naturalWidth)
  await page.getByText('批改我的重写步骤',{exact:true}).click()
  assert.equal(await page.evaluate(()=>verifyCropPacket.id),'rewrite-original')
  await page.evaluate(()=>receive({type:'cropChecked',id:'rewrite-original',ticket:verifyCropPacket.ticket,ok:true}))
  assert.match(await page.evaluate(()=>askPacket.messages.at(-1).content),/错题重做批改/)
  await page.evaluate(()=>receive({type:'end',request:askPacket.request}))
  console.log('PASS: lightweight split, math formula fix, guided solve and check-rewrite lasso')
 }
 await reviewCropChecks(page)
 {
  // StudyCoach weak points, explicit consent before generate, separate hint/explanation toggles, note jump & outcome writeback.
  await page.evaluate(()=>receive({type:'init',sessions:[],page:'note1',origin:{noteId:'book1',noteName:'高数草稿本',pageId:'note1',pageIndex:0},full:true,home:false,profile:{ready:true,vision:true}}))
  await page.click('#tab-deck')
  await page.click('#deck-coach-tab')
  assert.equal(await page.evaluate(()=>coachLoadPacket.type),'coachLoad')
  // Empty state when no memory cards exist
  await page.evaluate(()=>receive({type:'coachState',cards:[],points:[],plan:[],practices:[],today:20000,modelReady:true}))
  assert.match(await page.locator('#pane-deck').textContent(),/暂无薄弱点记忆/)
  // Populate weak points + 7-day plan
  await page.evaluate(()=>receive({
   type:'coachState',
   cards:[{cardId:'c1',title:'求定积分',problemType:'换元法',topics:['积分'],mistakeTags:['漏换上限'],days:0,due:true,reps:0,lapses:2,selected:true}],
   points:[{topic:'积分',reason:'1 道错题，1 道待复习',weight:2.9,evidenceCardIds:['c1'],problemTypes:['换元法'],mistakes:['漏换上限']}],
   plan:[{day:20000,offset:0,topic:'积分',count:1}],
   practices:[],today:20000,modelReady:true
  }))
  assert.match(await page.locator('#pane-deck').textContent(),/积分/)
  assert.match(await page.locator('#pane-deck').textContent(),/漏换上限/)
  // Clicking generate opens confirmation dialog without sending yet
  await page.evaluate(()=>{window.coachGeneratePacket=null})
  await page.getByRole('button',{name:'生成变式练习',exact:true}).click()
  assert.equal(await page.evaluate(()=>coachGeneratePacket),null)
  assert.match(await page.locator('.library').textContent(),/不发送原题、笔记原文、图片或卡片 ID/)
  await page.getByRole('button',{name:'确认生成',exact:true}).click()
  assert.equal(await page.evaluate(()=>coachGeneratePacket.topic),'积分')
  assert.equal(await page.evaluate(()=>coachGeneratePacket.count),1)
  // Error & retry state
  await page.evaluate(()=>receive({type:'coachError',code:'TIMEOUT',text:'变式练习生成超时，请重试'}))
  assert.match(await page.locator('.coach-err').textContent(),/超时/)
  await page.getByRole('button',{name:'重试生成',exact:true}).click()
  assert.equal(await page.evaluate(()=>coachGeneratePacket.topic),'积分')
  // Practice item renders question only; hint & explanation stay hidden until toggled separately
  await page.evaluate(()=>receive({type:'coachPractice',topic:'积分',items:[{id:'pr1',topic:'积分',question:'计算 $\\int_0^1 x\\,dx$',hint:'检查积分上下限是否同步',explanation:'原函数为 $\\frac{1}{2}x^2$，答案 $\\frac{1}{2}$',status:'pending',noteSummary:''}]}))
  const beforeReveal=await page.locator('.practice-card').textContent()
  assert.doesNotMatch(beforeReveal,/检查积分上下限是否同步/)
  assert.doesNotMatch(beforeReveal,/原函数为/)
  await page.getByRole('button',{name:'查看提示',exact:true}).click()
  assert.match(await page.locator('.practice-card').textContent(),/检查积分上下限是否同步/)
  assert.doesNotMatch(await page.locator('.practice-card').textContent(),/原函数为/)
  await page.getByRole('button',{name:'查看解析',exact:true}).click()
  assert.match(await page.locator('.practice-card').textContent(),/原函数为/)
  // Jump to notebook handwriting & receive outcome writeback
  await page.getByRole('button',{name:'✎ 写入笔记手写',exact:true}).click()
  assert.equal(await page.evaluate(()=>practiceInNotePacket.id),'pr1')
  await page.evaluate(()=>receive({type:'practiceOutcome',id:'pr1',status:'passed',summary:'步骤完整无误',archivedCardId:''}))
  assert.match(await page.locator('.practice-card').textContent(),/已掌握/)
  assert.match(await page.locator('.practice-card').textContent(),/步骤完整无误/)
  console.log('PASS: StudyCoach weak points, consent dialog, isolated hint/explanation, jump & outcome writeback')
 }
 assert.deepEqual(errors,[])
 await (await import('./deck.test.mjs')).deckChecks(browser,html)
 await (await import('./adaptive.test.mjs')).adaptiveChecks(browser,html)
 console.log('PASS')
}finally{await browser.close()}

async function reviewCropChecks(page){
 const feed=d=>page.evaluate(d=>receive(d),d)
 const click=name=>page.getByRole('button',{name,exact:true}).click()
 const count=()=>page.evaluate(()=>asks)
 const privateText=/甲专属题干|甲专属答案|甲专属错因|错题重做批改/
 const init=()=>feed({type:'init',sessions:[],page:'paper',full:false,profile:{ready:true,vision:true}})
 const begin=async()=>{
  await init()
  await feed({type:'review',id:'review-a',card:{question:'甲专属题干',answer:'甲专属答案',mistake:'甲专属错因',images:[],widgets:[]}})
  await click('✎ 圈画批改重写')
 }
 const [a,b]=await page.evaluate(()=>['one','two'].map(label=>{
  const canvas=document.createElement('canvas'),g=canvas.getContext('2d')
  g.fillStyle='white';g.fillRect(0,0,300,150);g.fillStyle='black';g.fillText(label,5,15)
  return canvas.toDataURL('image/jpeg')
 }))
 const file=async(image,captureId,refreshed=false)=>{
  await feed({type:'file',image,captureId,refreshed})
  await page.waitForFunction(()=>document.querySelector('#preview img')?.naturalWidth)
 }
 const verify=async(id,ok=true)=>{
  const result=await page.evaluate(()=>verifyCropPacket)
  assert.equal(result.id,id)
  await feed({type:'cropChecked',id,ticket:result.ticket,ok})
 }
 const finish=async(error='')=>page.evaluate(error=>{
  const request=askPacket.request
  if(!error)receive({type:'delta',request,text:'合成反馈'})
  receive({type:'end',request,error})
 },error)
 const ordinary=async(image,id)=>{
  const before=await count()
  assert.equal(await page.locator('#preview .quick').getByText('批改我的重写步骤').count(),0)
  await click('检查解题过程')
  if(id)await verify(id)
  assert.equal(await count(),before+1)
  assert.equal(await page.evaluate(image=>askPacket.image===image,image),true)
  assert.equal(await page.evaluate(re=>askPacket.messages.some(m=>re.test(m.content)),privateText),false)
  await finish()
 }
 // Removing a capture consumes the check, including its unedited placeholder.
 await begin();await file(a,'removed');await click('移除图片')
 assert.equal(await page.evaluate(()=>dismissCropPacket.id),'removed')
 assert.equal(await page.inputValue('#composer textarea'),'')
 await file(b,'next');await ordinary(b,'next')
 // File picker images have no capture ID. Neither they nor a later crop can claim the check.
 await begin();await file(b);await ordinary(b)
 await file(a,'unrelated');await ordinary(a,'unrelated')
 await begin();await page.click('#add');await file(b,'another-chat');await ordinary(b,'another-chat')
 // Replace while verification is pending. Neither a late success nor a stale
 // refresh may send the old question or restore the old shortcuts.
 await begin();await file(a,'checking')
 const before=await count()
 await click('指出哪一步错了')
 assert.equal(await count(),before)
 assert.doesNotMatch(await page.inputValue('#composer textarea'),privateText)
 await page.fill('#composer textarea','只核对乙题')
 await file(a,'replacement')
 await verify('checking')
 await feed({type:'file',image:b,captureId:'checking',refreshed:true})
 assert.equal(await count(),before)
 assert.equal(await page.inputValue('#composer textarea'),'只核对乙题')
 await ordinary(a,'replacement')
 // A refresh of the same native selection and a profile redraw keep its binding.
 await begin();await file(a,'refresh')
 await click('批改我的重写步骤');await verify('refresh',false)
 await click('更新题图');await file(b,'refresh',true)
 await feed({type:'profile',profile:{ready:true,vision:true}})
 await click('只给下一步提示');await verify('refresh')
 const checked=()=>page.evaluate(image=>{
  const text=askPacket.messages.at(-1).content
  return askPacket.image===image&&['甲专属题干','甲专属答案','甲专属错因','只给下一步提示'].every(part=>text.includes(part))
 },b)
 assert.equal(await checked(),true)
 assert.equal(await page.evaluate(re=>re.test(JSON.stringify(savePacket.sessions)),privateText),false)
 await finish('模拟中断')
 // Retry can use only the reconfirmed original picture. The new draft and crop stay independent.
 await file(a,'retry-other')
 await page.fill('#composer textarea','乙题草稿')
 const prior=await count()
 await click('重新尝试')
 assert.equal(await page.locator('.reuse img').getAttribute('src'),b)
 assert.equal(await page.locator('.reuse img').evaluate(el=>el.clientHeight>=100),true)
 assert.match(await page.locator('.reuse').innerText(),/甲专属题干/)
 await click('取消')
 assert.equal(await count(),prior)
 await click('重新尝试');await click('用原图重试')
 assert.equal(await checked(),true)
 await finish()
 await page.evaluate(()=>{window.readPicturePacket=null})
 await click('重新生成')
 // A successful retry replaces the question object, so the next retry resolves
 // the saved picture by its opaque ID instead of reusing the new attachment.
 await page.waitForFunction(()=>!!window.readPicturePacket)
 assert.equal(await page.evaluate(()=>readPicturePacket.id===savePacket.sessions[0].messages[0].pictureId),true)
 await page.evaluate(src=>receive({type:'picture',id:readPicturePacket.id,src}),b)
 await click('用原图重试')
 assert.equal(await checked(),true)
 await finish()
 assert.equal(await page.inputValue('#composer textarea'),'乙题草稿')
 await ordinary(a,'retry-other')
 // Older sessions saved the expanded grading text. Do not replay it as
 // conversation context when checking a different attachment.
 await feed({type:'init',page:'paper',full:false,profile:{ready:true,vision:true},sessions:[{
  id:'old',title:'合成会话',page:'paper',messages:[
   {role:'user',text:'【错题重做批改】\n原题：甲专属题干\n参考答案：甲专属答案\n上次错因：甲专属错因',attached:true},
   {role:'assistant',parts:[{text:'合成反馈'}]}
  ]
 }]})
 await file(b,'after-reload');await ordinary(b,'after-reload')
 // Old messages are rendered through a view only. Preserve the original history and ordinary code.
 const oldBody='保留正文 $x^2$。\n\n\x60\x60\x60js\nconst review = {mistake:1}\n\x60\x60\x60\n\n\x60\x60\x60\nreview\n{"question":"原函数","problemType":"复合求导","mistake":"旧字段","tags":[]}\n\x60\x60\x60'
 const legacy=[{id:'history-v9',title:'自制旧会话',page:'paper',messages:[
  {role:'user',text:'请解释 review 这个词'},
  {role:'assistant',parts:[{text:oldBody}]}
 ]}]
 await feed({type:'init',page:'paper',profile:{ready:true,vision:true},sessions:legacy})
 assert.match(await page.locator('main').innerText(),/请解释 review 这个词/)
 assert.match(await page.locator('main .assistant').innerText(),/保留正文/)
 assert.equal(await page.locator('main .assistant .katex').count(),1)
 assert.match(await page.locator('main .assistant pre').innerText(),/const review/)
 assert.doesNotMatch(await page.locator('main .assistant').innerText(),/problemType|旧字段/)
 await page.fill('#composer textarea','继续')
 await page.click('#send')
 assert.equal(await page.evaluate(()=>savePacket.sessions[0].messages[1].parts[0].text),oldBody)
 await finish()
 await begin();await file(a,'default')
 await page.click('#send');await verify('default')
 assert.equal(await page.evaluate(()=>askPacket.messages.at(-1).content.includes('甲专属题干')),true)
 await finish('中断')
 await click('重新尝试')
 const oldCount=await count()
 await click('重新圈选')
 await file(b,'replacement-question')
 await click('批改我的重写步骤');await verify('replacement-question')
 assert.equal(await page.evaluate(src=>askPacket.image===src&&askPacket.messages.at(-1).content.includes('甲专属题干'),b),true)
 assert.equal(await count(),oldCount+1)
 await finish()
 await click('重新生成')
 // Wait for the real load before simulating a later failure, otherwise onload wins the race.
 await page.waitForFunction(()=>document.querySelector('.reuse .primary')?.disabled===false)
 await page.evaluate(()=>{const img=document.querySelector('.reuse img');img.dispatchEvent(new Event('error'))})
 assert.equal(await page.locator('.reuse .primary').isDisabled(),true)
 await click('重新加载')
 await page.waitForFunction(()=>!document.querySelector('.reuse .primary')?.disabled)
 await click('取消')
 assert.equal(await count(),oldCount+1)
 console.log('PASS: rewrite crop binding, removal, replacement, stale verification, refresh and original-only retry')
}
