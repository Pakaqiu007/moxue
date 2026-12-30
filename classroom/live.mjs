// Only synthetic maths questions go to the official API. Never persist credentials.
import fs from 'node:fs'
import {system,blocks} from './protocol.js'
import {createInterface} from 'node:readline'
const file='../.work/deepseek.json'
fs.mkdirSync('../.work',{recursive:true})
const input=createInterface({input:process.stdin,terminal:false})
if(process.stdin.isTTY)process.stdin.setRawMode(true)
async function keyFromInput(){
 console.log('ready')
 for await (const line of input)return line.trim()
}
const key=process.env.DEEPSEEK_API_KEY||await keyFromInput()
input.close()
if(process.stdin.isTTY)process.stdin.setRawMode(false)
process.stdin.pause()
const askList=['我不理解 r=1+cosθ 是怎么画出来的，你能动态演示一下吗？','为什么定积分可以表示面积？','矩阵乘法的几何意义是什么？','这道题为什么要用圆环法？请选一个有内孔的例子。','PID 三个参数分别有什么作用？','两个频率接近的正弦波相加，为什么声音忽强忽弱？能让我调频率吗？','电容经电阻充电为什么越充越慢？让我调电阻和电容。','请画出 z=x²-y²，为什么原点既像谷底又像山顶？']
const headers={'content-type':'application/json',authorization:'Bearer '+key}
const base='https://api.deepseek.com'
const models=await fetch(base+'/models',{headers,redirect:'error',signal:AbortSignal.timeout(18000)})
if(!models.ok){console.log('models HTTP',models.status);process.exit(1)}
const catalog=(await models.json()).data
console.log('models',catalog.map(m=>m.id))
const model=catalog.find(m=>m.id==='deepseek-flash')?.id||catalog.find(m=>m.id==='deepseek-v4-flash')?.id||catalog.find(m=>m.id==='deepseek-chat')?.id
if(!model)process.exit(2)
const retry=process.argv.includes('--retry')
const results=retry?JSON.parse(fs.readFileSync(file)).results:[]
async function ask(q,prev){
 const messages=[{role:'system',content:system}]
 const known={}
 if(prev){
  messages.push({role:'user',content:prev.q},{role:'assistant',content:prev.answer})
  for(const p of blocks(prev.answer))if(p.w)known[p.w.id]=p.w
 }
 messages.push({role:'user',content:q})
 const r=await fetch(base+'/chat/completions',{method:'POST',headers,redirect:'error',signal:AbortSignal.timeout(95000),body:JSON.stringify({model,messages,stream:true,max_tokens:1800,thinking:{type:'disabled'}})})
 if(!r.ok){console.log('HTTP',r.status);return}
 let answer='',n=0,done=false
 for await(const line of createInterface({input:(await import('node:stream')).Readable.fromWeb(r.body)})){
  if(!line.startsWith('data:'))continue
  const s=line.slice(5).trim()
  if(s==='[DONE]'){done=true;break}
  const v=JSON.parse(s).choices?.[0]?.delta?.content
  if(v){answer+=v;n++}
 }
 const parts=blocks(answer,known)
 const entry={q,answer,done,deltas:n,renderers:parts.filter(p=>p.w).map(p=>p.w.renderer),errors:parts.filter(p=>p.error).map(p=>p.error)}
 console.log(q,entry.renderers,entry.errors,n,done)
 results.push(entry)
 fs.writeFileSync(file,JSON.stringify({model,results},null,2))
 return entry
}
if(retry){
 await ask(askList.at(-1)+' 请用可旋转的三维曲面展示。')
 process.exit(0)
}
const first=await ask(askList[0])
if(!first)process.exit(1)
for(let i=1;i<8;i+=2)await Promise.all(askList.slice(i,i+2).map(q=>ask(q).catch(e=>console.log('transport',e.name))))
await ask('把刚才的曲线改成玫瑰线，保留原来的控件，动画速度减半。请用 patch 修改。',first)
process.exit(0)
