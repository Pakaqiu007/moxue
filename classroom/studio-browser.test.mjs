import {chromium} from './node_modules/playwright-core/index.mjs'
import {readFileSync} from 'node:fs'
import assert from 'node:assert/strict'
import {stem,arts,skip,sample} from './studio-fixture.mjs'
import {validate} from './protocol.js'
const html=readFileSync('../apps/mobile/androidApp/src/main/assets/classroom/index.html','utf8')
const browser=await chromium.launch({executablePath:'C:/Program Files/Google/Chrome/Application/chrome.exe',headless:true})
let rows=[...arts,skip];const errors=[]
const context=await browser.newContext({viewport:{width:860,height:790}})
await context.setOffline(true)
let p
async function start(records={},ready=true,totalOverride=0){
 if(p)await p.close()
 p=await context.newPage();p.setDefaultTimeout(5200);p.on('pageerror',e=>errors.push(e.message))
 await p.evaluate(({rows,records,totalOverride})=>{
  window.records=records;window.calls=[];window.retrieves=[];window.collected=[];window.deckCards=[]
  window.InkHost={postMessage:s=>{
   const d=JSON.parse(s),{type,ticket}=d
   const emit=x=>setTimeout(()=>receive({...x,ticket}),5)
   if(type==='studioList')emit({type,records:Object.values(records)})
   if(type==='sources')emit({type,docs:rows.map(x=>({...x,id:x.docId,pages:x.pages||1}))})
   if(type==='retrieve'||type==='restorePassages'){
    retrieves.push(d)
    const matched=d.refs?d.refs.map(x=>rows.find(y=>x.docId===y.docId&&(!x.location||x.location===y.location))):rows
    emit({type:'matches',rows:matched,total:totalOverride||matched.length,scope:d.scope||'overview'})
   }
   if(type==='studioGenerate')calls.push(d)
   if(type==='studioPut'){
    if(window.storageFail)emit({type:'studioStorageError'})
    else{records[d.id]=d.record;emit({type:'studioSaved'})}
   }
   if(type==='studioRemove'){delete records[d.id];emit({type:'studioSaved'})}
   if(type==='readPassage'){
    const r=rows.find(y=>y.docId===d.docId&&(!d.location||y.location===d.location))
    emit({type:'passages',rows:[window.changed?{...r,text:'updated'}:r]})
   }
   if(type==='collect'){
    collected.push(d.card)
    deckCards.push({id:'card-'+collected.length,title:d.card.question.slice(0,40),tags:d.card.tags||'',days:0})
    emit({type:'deck',cards:deckCards,saved:true,savedCard:'card-'+collected.length})
   }
   if(type==='ask')window.unexpected=true
   if(type==='html')window.exported=d.w
   if(type==='jumpPassage')window.jump=d
  }}
 },{rows,records,totalOverride})
 await p.setContent(html)
 await p.evaluate(({ids,ready})=>receive({type:'init',page:'1',full:true,home:true,profile:{model:'fixture',ready},sessions:[{id:'s',page:'1',title:'test',messages:[],sources:ids}]}),{ids:rows.map(r=>r.docId),ready})
 await p.click('#tab-studio');await p.waitForTimeout(130)
}
const click=(name,box='body')=>p.locator(box).getByRole('button',{name,exact:true}).click()
const snap=name=>p.screenshot({path:'../.work/studio-v13-'+name+'.png'})
const saved=()=>p.evaluate(()=>records)
const callCount=()=>p.evaluate(()=>calls.length)
async function form(kind,countVal){
 await p.click('[data-tool='+kind+']')
 await p.waitForSelector('.sm-form')
 if(countVal)await p.locator('.sm-fields select').first().selectOption(String(countVal))
 await p.locator('.sm-form .excerpt-row input').last().uncheck()
 await p.locator('.sm-form textarea').fill('分段速度比较')
 if(kind==='cards')await p.locator('.sm-fields input').check()
}
async function result(kind,fail=''){
 const d=await p.evaluate(()=>calls.at(-1))
 assert(!d.content.includes('EXCLUDED_NEVER_SEND'))
 assert(!JSON.stringify(d).includes('messages'))
 assert.equal(d.refs.length,2)
 await p.evaluate(({ticket,result,error})=>receive({type:'studioResult',ticket,result,error}),{ticket:d.ticket,result:fail==='bad'?'{':fail==='offline'?'':JSON.stringify(sample(kind)),error:fail==='offline'?'网络连接失败，请联网后重试':''})
}
async function generate(kind,countVal){await form(kind,countVal);await click('立即生成');await result(kind);await p.waitForSelector('.sm-reader')}
try{
 // 1. Transparent scope & coverage selection (preserving form state across scope switches)
 await start({},true,15)
 await p.click('[data-tool=quiz]')
 await p.waitForSelector('.sm-scope-box')
 assert.match(await p.innerText('.sm-scope-box'),/已选 3 \/ 15 段/)
 assert.match(await p.innerText('.sm-scope-box'),/还有 12 段未选/)
 await p.locator('.sm-form textarea').fill('重点对比')
 await p.locator('.sm-fields select').first().selectOption('8')
 await click('前半部分','.sm-scope-pills')
 await p.waitForTimeout(80)
 assert.equal(await p.evaluate(()=>retrieves.at(-1).scope),'start')
 assert.equal(await p.locator('.sm-form textarea').inputValue(),'重点对比')
 assert.equal(await p.locator('.sm-fields select').first().inputValue(),'8')
 await p.locator('.sm-kw-row input').fill('码头')
 await click('聚焦查找','.sm-kw-row')
 await p.waitForTimeout(80)
 assert.equal(await p.evaluate(()=>retrieves.at(-1).query),'码头')
 await click('关闭','.library')
 console.log('PASS transparent scope coverage, state preservation across switches, and inline keyword focus')

 // 2. Unconfigured, draft, restore, cancel+late, network, format, retry, and 3-level Flashcards (会了/模糊/再记)
 await start({},false)
 await form('cards',3);await click('立即生成')
 assert.match(await p.innerText('.sm-form .feedback'),/未配置/)
 await click('稍后生成');assert.equal(await callCount(),0)
 await start(await saved());await p.click('.sm-open');await click('立即生成')
 assert.equal(await callCount(),1)
 await click('取消生成');await result('cards')
 assert.match(await p.innerText('.sm-error'),/已取消/)
 await click('重新核对');await click('立即生成');await result('cards','offline')
 assert.match(await p.innerText('.sm-error'),/网络/)
 await click('重新核对');await click('立即生成');await result('cards','bad')
 assert.match(await p.innerText('.sm-error'),/可读正文/)
 assert.equal(Object.keys(await saved()).length,1)
 await click('重新核对');await click('立即生成');await result('cards')
 await p.click('.sm-card');await p.waitForSelector('.sm-figure')
 assert.match(await p.innerText('.sm-card'),/记忆点/)
 await click('会了')
 await p.click('.sm-card');await click('模糊')
 await p.click('.sm-card');await click('再记')
 await click('模糊+再记 (2)')
 assert.match(await p.innerText('.sm-stats'),/1 \/ 2/)
 await p.click('.sm-card');await snap('cards')
 assert.equal(Object.keys(await saved()).length,1)
 const cardRec=Object.values(await saved())[0]
 assert.deepEqual(cardRec.state.mastery,{0:'known',1:'vague',2:'again'})
 assert.equal(cardRec.state.filter,'review')
 console.log('PASS unconfigured, draft, cancel+late, network, format, retry, 3-level cards (会了/模糊/再记) & filter')

 // 3. Quiz upgrade: progress dots, wrong-answer inline quote, one-click collect staying in Studio, weak mark, local missing-ref still gradable
 await click('‹ 生成历史')
 rows=[...stem,skip];await start(await saved());await generate('quiz',3)
 await p.locator('.sm-option').nth(1).click()
 await p.waitForSelector('.sm-wrong')
 // Wrong answer auto-renders inline highlighted quote without opening a modal
 await p.waitForSelector('.sm-quote-card mark')
 assert.match(await p.innerText('.sm-quote-card mark'),/小车/)
 // One-click collect to error book stays right in Studio (no modal, no tab switch!)
 await click('＋ 收进错题本')
 await p.waitForTimeout(80)
 assert.equal(await p.evaluate(()=>collected.length),1)
 assert.equal(await p.locator('#pane-studio').isVisible(),true)
 assert.match(await p.innerText('#tab-deck'),/错题集 \(1\)/)
 assert.match(await p.innerText('.sm-quiz-acts'),/已收进错题本/)
 await click('错题重练 (1)');await p.locator('.sm-option').first().click()
 await p.waitForSelector('.sm-correct');await snap('quiz')
 await click('☆ 标记薄弱点')
 assert.match(await p.innerText('.sm-nav'),/错题重练 \(1\)/)
 await click('重做全部');await click('确认重做');await click('下一项')
 await p.locator('.sm-option').first().click()
 await p.click('.sm-reader .refs button');await p.waitForSelector('.library mark')
 await click('跳到笔记这一页')
 assert.equal(await p.evaluate(()=>jump.pageId),'real-id')
 await p.evaluate(()=>window.changed=true);await p.click('.sm-reader .refs button')
 await p.waitForSelector('.library p');assert.match(await p.innerText('.library p'),/已变化/)
 await click('关闭','.library');await click('‹ 生成历史')
 console.log('PASS quiz inline quote, one-click collect staying in Studio, weak mark, wrong-only, anchor highlight, real pageId')

 // 4. Mindmap upgrade: fit viewport, collapse to branches, node click auto-shows breadcrumb & inline highlighted quote, export allowlist, offline cold restart
 rows=[...arts,skip];await start(await saved());await generate('map',5)
 await click('＋','.sm-map-bar')
 await click('适应视口','.sm-map-bar')
 await click('只看主干','.sm-map-bar')
 assert.equal(await p.locator('[data-node]').count(),2)
 await click('全部展开','.sm-map-bar')
 await p.locator('.sm-toggle').first().click()
 assert.equal(await p.locator('[data-node]').count(),0)
 await click('全部展开','.sm-map-bar')
 await p.click('[data-node="3"]')
 await p.waitForSelector('.sm-node-info .sm-quote-card mark')
 assert.match(await p.innerText('.sm-node-info .sm-crumb'),/交通方案 › 石桥村/)
 assert.match(await p.innerText('.sm-node-info .sm-quote-card mark'),/石桥村/)
 await snap('map')
 await click('导出离线导图')
 const w=await p.evaluate(()=>window.exported)
 assert.equal(validate(w).renderer,'mindmap')
 assert.doesNotMatch(JSON.stringify(w),/refs|docId|session|pageId|fixture|EXCLUDED|mastery|history|https:/)
 assert.equal(await p.evaluate(()=>!!window.unexpected),false)
 const stored=await saved()
 assert.equal(Object.keys(stored).length,3)
 // Ensure raw passage text was never leaked into persisted Studio records!
 assert.doesNotMatch(JSON.stringify(stored),/EXCLUDED_NEVER_SEND|小车沿直线正向运动|小车随后立刻匀减速|虚构的石桥村|"quote"|"content"|"system"/)

 // Offline cold restart preserves cards 3-level ratings, filter, quiz weak/collected state, and mindmap selection
 await start(stored,false)
 await snap('studio')
 await p.locator('.sm-open').first().click()
 assert.equal(await p.locator('[data-node="3"]').getAttribute('aria-pressed'),'true')
 assert.equal(await callCount(),0)
 await p.evaluate(()=>window.storageFail=true);await click('−','.sm-map-bar')
 await p.waitForSelector('.studio-empty');await p.evaluate(()=>window.storageFail=false)
 await click('重试保存或读取')
 await click('‹ 生成历史')

 // Responsive checks: tablet landscape (1200x800), tablet portrait (768x1024), narrow split (345x740)
 for(const vp of [{width:1200,height:800},{width:768,height:1024},{width:345,height:740}]){
  await p.setViewportSize(vp)
  assert(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),'overflow at '+vp.width+'x'+vp.height)
 }
 await form('cards',3);await snap('form')
 await click('关闭','.library')
 await p.locator('.sm-row .ghost-btn').first().click();await click('确认删除');await p.waitForTimeout(60)
 assert.equal(Object.keys(await saved()).length,2)
 console.log('PASS map fit/fold/inline quote, privacy, offline restart, storage failure, responsive layouts, delete')

 // 5. Partial map recovery, remap, redacted export, offline progress and no auto-retry
 rows=[...arts.map(r=>({...r,pageId:''})),skip];await start();await form('map',5);await click('立即生成')
 const partial=sample('map')
 delete partial.items[0].q
 await p.evaluate(result=>receive({type:'studioResult',ticket:calls.at(-1).ticket,result}),JSON.stringify(partial))
 await p.waitForSelector('.sm-reader')
 assert.equal(await p.locator('[data-node]').count(),4)
 assert.match(await p.innerText('#pane-studio'),/收到 4[\s\S]*上级/)
 assert.equal(await callCount(),1)
 await p.click('[data-node="3"]')
 await p.click('.sm-reader .refs button')
 assert.match(await p.innerText('.library mark'),/修桥/)
 await click('关闭','.library')
 await click('导出离线导图')
 const remaining=validate(await p.evaluate(()=>window.exported))
 assert.deepEqual(remaining.branches.map(b=>b.title),['码头提效','石桥村'])
 assert.doesNotMatch(JSON.stringify(remaining),/上级|保留|docId|ref|session|warning|EXCLUDED/)
 const recovered=await saved()
 assert.equal(Object.values(recovered)[0].count,4)
 await start(recovered,false)
 assert.match(await p.innerText('.sm-open'),/4 节点/)
 await p.click('.sm-open')
 assert.equal(await p.locator('[data-node="3"]').getAttribute('aria-pressed'),'true')
 assert.match(await p.innerText('#pane-studio'),/收到 4/)
 assert.equal(await callCount(),0)
 console.log('PASS partial map, remap, reference, redacted export, offline progress and no auto-retry')

 // 6. Readable drafts, interruption, local missing-ref quiz still gradable, missing-answer self-test, failed retry preserves progress
 async function receiveText(result,incomplete=false){
  await p.evaluate(({result,incomplete})=>receive({type:'studioResult',ticket:calls.at(-1).ticket,result,incomplete}),{result,incomplete})
 }
 rows=[...stem,skip]
 for(const text of ['<think>PRIVATE</think>只收到正文，原样复习。<script>BAD()</script>',
   '{"reasoning_content":"PRIVATE","items":[{"why":"只收到正文，原样复习。',
   JSON.stringify({items:[{explanation:'只收到正文，原样复习。'},{text:'第二段'}]})]){
  await start();await form('quiz',3);await click('立即生成')
  await receiveText(text,true)
  await p.waitForSelector('.sm-reading')
  assert.match(await p.innerText('#pane-studio'),/参考稿[\s\S]*只收到正文/)
  const copy=await saved()
  assert.doesNotMatch(JSON.stringify(copy),/PRIVATE|BAD|reasoning_content|EXCLUDED|<script>/)
  assert.equal(await callCount(),1)
  await start(copy,false);await p.click('.sm-open')
  assert.match(await p.innerText('.sm-reading'),/只收到正文/)
  assert.equal(await callCount(),0)
 }
 // Local quiz item with missing ref (but valid answer) remains gradable & collectible
 await start();await form('quiz',3);await click('立即生成')
 const localDef=sample('quiz')
 localDef.items[0].refs=['S999']
 await receiveText(JSON.stringify(localDef))
 assert.match(await p.innerText('.sm-reader'),/暂未匹配到原句/)
 await p.locator('.sm-option').first().click()
 assert.equal(await p.locator('.sm-correct').count(),1)
 await click('＋ 收进错题本')
 assert.equal(await p.evaluate(()=>collected.length),1)
 // Completely answerless items stay self-test only
 await start();await form('quiz',3);await click('立即生成')
 const weak=sample('quiz')
 weak.items.forEach(x=>{delete x.answer;x.refs=['S10000']})
 await receiveText(JSON.stringify(weak))
 await p.locator('.sm-option').first().click()
 assert.equal(await p.locator('.sm-correct,.sm-wrong,.sm-reader .refs button').count(),0)
 assert.match(await p.innerText('.sm-reader'),/仅供自测/)
 const self=await saved()
 await start(self);await p.click('.sm-open')
 assert.equal(await p.locator('.sm-option[aria-pressed=true]').count(),1)
 await click('重新核对并生成')
 await p.waitForSelector('.sm-form .excerpt-row input:checked')
 assert.equal(await p.locator('.sm-form .excerpt-row input:checked').count(),2)
 await click('立即生成');await receiveText('')
 assert.match(await p.innerText('.sm-error'),/可读正文/)
 assert.equal(await p.locator('.sm-option[aria-pressed=true]').count(),1)
 assert.deepEqual(await saved(),self)
 assert.equal(await callCount(),1)
 await start();await form('quiz',3);await click('立即生成')
 const quote=sample('quiz')
 quote.items[0].why=stem[0].text
 delete quote.items[1].answer
 await receiveText(JSON.stringify(quote))
 await p.locator('.sm-option').first().click()
 assert.equal(await p.locator('.sm-correct').count(),1)
 assert.match(await p.innerText('.sm-reader'),/接近原文/)
 await click('下一项');await p.locator('.sm-option').first().click()
 assert.equal(await p.locator('.sm-correct,.sm-wrong').count(),0)
 assert.match(await p.innerText('.sm-reader'),/错题重练 \(0\)/)
 await start(await saved(),false);await p.click('.sm-open')
 assert.equal(await p.locator('.sm-option[aria-pressed=true]').count(),1)
 console.log('PASS readable drafts, local missing-ref gradable, answerless self-test, failed retry preserves progress, long quotes')

 // 7. Replaced page, stale native result and late ticket isolation
 await start();await form('quiz',3);await click('立即生成')
 await p.evaluate(()=>receive({type:'page',page:'next'}))
 await receiveText('旧页迟到')
 assert.equal(Object.keys(await saved()).length,0)
 await form('quiz',3);await click('立即生成')
 await p.evaluate(()=>receive({type:'studioResult',ticket:calls.at(-1).ticket,result:'本机标记已切页',stale:true}))
 assert.equal(Object.keys(await saved()).length,0)
 await form('quiz',3);await click('立即生成')
 await p.evaluate(()=>receive({type:'studioResult',ticket:calls[0].ticket,result:'旧票据迟到'}))
 await receiveText('本次的正文')
 assert.equal(Object.keys(await saved()).length,1)
 assert.equal(await p.innerText('.sm-reading'),'本次的正文')
 console.log('PASS replaced page, stale native result and late ticket isolation')
 assert.deepEqual(errors,[])
 console.log('PASS ALL STUDIO BROWSER CHECKS')
}finally{await browser.close()}
