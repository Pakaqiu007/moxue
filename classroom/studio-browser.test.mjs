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
async function start(records={},ready=true){
 if(p)await p.close()
 p=await context.newPage();p.setDefaultTimeout(5200);p.on('pageerror',e=>errors.push(e.message))
 await p.evaluate(({rows,records})=>{
  window.records=records;window.calls=[]
  window.InkHost={postMessage:s=>{
   const d=JSON.parse(s),{type,ticket}=d
   const emit=x=>setTimeout(()=>receive({...x,ticket}),5)
   if(type==='studioList')emit({type,records:Object.values(records)})
   if(type==='sources')emit({type,docs:rows.map(x=>({...x,id:x.docId}))})
   if(type==='retrieve'||type==='restorePassages')emit({type:'matches',rows:d.refs?d.refs.map(x=>rows.find(y=>x.docId===y.docId)):rows})
   if(type==='studioGenerate')calls.push(d)
   if(type==='studioPut'){
    if(window.storageFail)emit({type:'studioStorageError'})
    else{records[d.id]=d.record;emit({type:'studioSaved'})}
   }
   if(type==='studioRemove'){delete records[d.id];emit({type:'studioSaved'})}
   if(type==='readPassage'){
    const r=rows.find(y=>y.docId===d.docId)
    emit({type:'passages',rows:[window.changed?{...r,text:'updated'}:r]})
   }
   if(type==='ask')window.unexpected=true
   if(type==='html')window.exported=d.w
   if(type==='jumpPassage')window.jump=d
  }}
 },{rows,records})
 await p.setContent(html)
 await p.evaluate(({ids,ready})=>receive({type:'init',page:'1',full:true,home:true,profile:{model:'fixture',ready},sessions:[{id:'s',page:'1',title:'test',messages:[],sources:ids}]}),{ids:rows.map(r=>r.docId),ready})
 await p.click('#tab-studio');await p.waitForTimeout(130)
}
const click=(name,box='body')=>p.locator(box).getByRole('button',{name,exact:true}).click()
const snap=name=>p.screenshot({path:'../.work/studio-v10-'+name+'.png'})
const saved=()=>p.evaluate(()=>records)
const callCount=()=>p.evaluate(()=>calls.length)
async function form(kind){
 await p.click('[data-tool='+kind+']')
 await p.locator('.sm-form .excerpt-row input').last().uncheck()
 await p.locator('.sm-form textarea').fill('分段速度比较')
 if(kind==='cards')await p.locator('.sm-fields input').check()
}
async function result(kind,fail=''){
 const d=await p.evaluate(()=>calls.at(-1))
 assert(!d.content.includes('EXCLUDED_NEVER_SEND'))
 assert(!JSON.stringify(d).includes('messages'))
 assert.equal(d.refs.length,2)
 await p.evaluate(({ticket,result,error})=>receive({type:'studioResult',ticket,result,error}),{ticket:d.ticket,result:fail==='bad'?'{':JSON.stringify(sample(kind)),error:fail==='offline'?'网络连接失败，请联网后重试':''})
}
async function generate(kind){await form(kind);await click('立即生成');await result(kind);await p.waitForSelector('.sm-reader')}
try{
 await start({},false)
 await form('cards');await click('立即生成')
 assert.match(await p.innerText('.sm-form .feedback'),/未配置/)
 await click('稍后生成');assert.equal(await callCount(),0)
 await start(await saved());await p.click('.sm-open');await click('立即生成')
 assert.equal(await callCount(),1)
 await click('取消生成');await result('cards')
 assert.match(await p.innerText('.sm-error'),/已取消/)
 await click('重新核对');await click('立即生成');await result('cards','offline')
 assert.match(await p.innerText('.sm-error'),/网络/)
 await click('重新核对');await click('立即生成');await result('cards','bad')
 assert.match(await p.innerText('.sm-error'),/格式/)
 assert.equal(Object.keys(await saved()).length,1)
 await click('重新核对');await click('立即生成');await result('cards')
 await p.click('.sm-card');await p.waitForSelector('.sm-figure')
 await click('已掌握');await p.click('.sm-card');await click('再练');await click('只练未掌握 (1)')
 await p.click('.sm-card');await snap('cards')
 assert.equal(Object.keys(await saved()).length,1)
 assert.equal(Object.values(await saved())[0].state.mastery[0],'known')
 console.log('PASS unconfigured, explicit draft, restore, cancel+late, network, format, retry, cards and figure')
 await click('‹ 生成历史')
 rows=[...stem,skip];await start(await saved());await generate('quiz')
 await p.locator('.sm-option').nth(1).click()
 await p.waitForSelector('.sm-wrong')
 await click('错题重练 (1)');await p.locator('.sm-option').first().click()
 await p.waitForSelector('.sm-correct');await snap('quiz')
 await click('重做全部');await click('确认重做');await click('下一项')
 await p.locator('.sm-option').first().click()
 await p.click('.sm-reader .refs button');await p.waitForSelector('.library mark')
 await click('跳到笔记这一页')
 assert.equal(await p.evaluate(()=>jump.pageId),'real-id')
 await p.evaluate(()=>window.changed=true);await p.click('.sm-reader .refs button')
 await p.waitForSelector('.library p');assert.match(await p.innerText('.library p'),/已变化/)
 await click('关闭','.library');await click('‹ 生成历史')
 console.log('PASS quiz, explanations, wrong-only, anchor highlight, real pageId, changed passage')
 rows=[...arts,skip];await start(await saved());await generate('map');await click('＋','.sm-reader');await p.locator('.sm-toggle').first().click()
 assert.equal(await p.locator('[data-node]').count(),0)
 await click('全部展开');await p.click('[data-node="3"]')
 await snap('map')
 await click('导出离线导图')
 const w=await p.evaluate(()=>window.exported)
 assert.equal(validate(w).renderer,'mindmap')
 assert.doesNotMatch(JSON.stringify(w),/refs|docId|session|pageId|fixture|EXCLUDED|mastery|history|https:/)
 assert.equal(await p.evaluate(()=>!!window.unexpected),false)
 const stored=await saved()
 assert.equal(Object.keys(stored).length,3)
 assert.doesNotMatch(JSON.stringify(stored),/EXCLUDED_NEVER_SEND|小车沿直线正向运动|小车随后立刻匀减速|\"quote\"|\"content\"|\"system\"/)
 await start(stored,false)
 await snap('studio')
 await p.locator('.sm-open').first().click()
 assert.equal(await p.locator('[data-node="3"]').getAttribute('aria-pressed'),'true')
 assert.equal(await callCount(),0)
 await p.evaluate(()=>window.storageFail=true);await click('−','.sm-reader >> .bar >> nth=0')
 await p.waitForSelector('.studio-empty');await p.evaluate(()=>window.storageFail=false)
 await click('重试保存或读取')
 await click('‹ 生成历史')
 await p.setViewportSize({width:345,height:740})
 assert(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth))
 await form('cards');await snap('form')
 await click('关闭','.library')
 await p.locator('.sm-row .ghost-btn').first().click();await click('确认删除');await p.waitForTimeout(60)
 assert.equal(Object.keys(await saved()).length,2)
 assert.deepEqual(errors,[])
 console.log('PASS map, zoom, fold, select, export allowlist, restart offline, progress, storage failure, narrow display, delete')
}finally{await browser.close()}
