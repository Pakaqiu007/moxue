// Renders only real SSE captures from live.mjs. It does not emulate the provider.
import {chromium} from 'playwright-core'
import fs from 'node:fs'
import assert from 'node:assert/strict'
import {blocks} from './protocol.js'
const {results,model}=JSON.parse(fs.readFileSync('../.work/deepseek.json'))
const browser=await chromium.launch({executablePath:process.env.CHROME||'C:/Program Files/Google/Chrome/Application/chrome.exe',headless:true})
const page=await browser.newPage({viewport:{width:680,height:960}})
const html=fs.readFileSync('../apps/mobile/androidApp/src/main/assets/classroom/index.html','utf8')
const prev={},report=[]
const errors=[]
page.on('pageerror',e=>errors.push(e.message))
try{
 await page.evaluate(()=>window.InkHost={postMessage(){}})
 await page.setContent(html)
 for(const {q,answer,deltas,done} of results){
  const parts=blocks(answer,prev)
  const session={id:'s',title:model,page:'p',messages:[{role:'user',text:q},{role:'assistant',parts}]}
  await page.evaluate(s=>window.receive({type:'init',page:'p',profile:{},sessions:[s]}),session)
  await page.waitForTimeout(650)
  const out=await page.locator('output').allTextContents()
  const renderers=parts.filter(p=>p.w).map(p=>p.w.renderer)
  assert.equal(out.length,renderers.length)
  const rejected=parts.filter(p=>p.error).length
  report.push({q,deltas,done,renderers,out,rejected})
  console.log(renderers,rejected,out.filter(x=>x.includes('停止')))
  if(renderers.includes('polar')&&answer.includes('"patch"'))assert.equal(parts.find(p=>p.w).w.state.speed,.5)
  if(renderers.includes('polar')||renderers.includes('surface')||renderers.includes('pid')){
   await page.locator('.card').first().screenshot({path:'../.work/'+renderers[0]+report.length+'.png'})
  }
 }
 assert.deepEqual(errors,[])
 const w=results.flatMap(x=>blocks(x.answer)).find(p=>p.w?.renderer==='custom').w
 const offline=html.replace('</head>','<meta name="widget" content="'+Buffer.from(JSON.stringify(w)).toString('base64')+'"></head>')
 const exported=await browser.newPage()
 await exported.setContent(offline);await exported.waitForTimeout(650)
 assert.match(await exported.locator('output').textContent(),/t = /)
 fs.writeFileSync('../.work/results.json',JSON.stringify(report,null,2))
}finally{await browser.close()}
