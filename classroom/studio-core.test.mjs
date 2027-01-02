import assert from 'node:assert/strict'
import {prepare,parseResult,redo,scopeFor,revision} from './studio-model.js'
import {sample,opts,rowsFor,skip} from './studio-fixture.mjs'
for(const kind of ['quiz','cards','map']){
 const rows=rowsFor(kind),ids=rows.map(x=>x.docId),o=opts(kind)
 const raw=sample(kind),job=prepare(o,rows,ids)
 assert(job.system.length<=2800,'system prompt must stay under Android 3000-char cap: '+job.system.length)
 const parse=x=>parseResult(JSON.stringify(x),job)
 assert.throws(()=>prepare(o,[...rows,skip],ids),/变化/)
 assert.throws(()=>prepare(o,[{...rows[0],text:'too little'}],ids),/偏少|太少|不足/)
 assert.throws(()=>prepare(o,[rows[0],rows[0]],ids),/重复/)
 assert.throws(()=>prepare(o,[{...rows[0],text:'1'.repeat(24000)}],ids),/上限|过长/)
 assert.throws(()=>parseResult('{"title":',job),/可读正文/)
 assert.throws(()=>parse({insufficient:true}),/不足/)
 assert.throws(()=>parse({items:[]}),/可读正文/)
 assert.deepEqual(JSON.parse(job.content).sources.map(s=>Object.keys(s)),[['id','lines'],['id','lines']])
 assert.equal(job.content.includes('EXCLUDED_NEVER_SEND'),false)
 const edit=f=>{const d=structuredClone(raw);f(d.items,d);return parse(d)}
 const title=rows[0].text.slice(0,12)
 const named=edit((a,d)=>{d.title=title;a[0].why=rows[0].text.slice(0,32)})
 assert.equal(named.title,title);assert.equal(named.items.length,o.count)
 assert.equal(named.items[0].warning,undefined)
 const long=edit((a,d)=>{d.title=rows[0].text.slice(0,60);a.forEach(x=>x.why=rows[0].text)})
 assert.match(long.warning,/接近原文/)
 assert.equal(long.title,rows[0].text.slice(0,60))
 assert(long.items.every(x=>x.why===rows[0].text&&x.warning.includes('接近原文')))
 assert.equal(long.reference,undefined)
 const collage=[rows[0].text.slice(0,32),rows[1].text.slice(0,32),rows[0].text.slice(-32)].join('分隔')
 assert.match(edit(a=>a[1].why=collage).items[1].warning,/接近原文/)
 const mixed=edit(a=>{a[0].refs=['S99','S4','S4'];a[1].q=a[0].q})
 assert.equal(mixed.items[0].refs.length,1)
 assert.equal(mixed.items[0].warning,undefined)
 assert.equal(mixed.refs[mixed.items[0].refs[0].index].docId,ids[1])
 assert.match(mixed.items[1].warning,/相近/)
 const missing=edit(a=>a.forEach(x=>x.refs=['S99']))
 assert(missing.reference&&missing.items.every(x=>!x.refs.length))
 const unsafe=edit(a=>a[0].q='<img src=x onerror=alert(1)>')
 assert(!JSON.stringify(unsafe).includes('onerror'));assert(unsafe.reading.includes(raw.items[0].why))
 const fallback=parseResult('<think>PRIVATE</think>正文保留<script>BAD()</script>',job)
 assert.equal(fallback.reading,'正文保留');assert.equal(fallback.reference,true)
 assert.equal(parseResult('[提示]保留可见文字',job).reading,'[提示]保留可见文字')
 assert.equal(parseResult('思考过程：\nPRIVATE\n最终答案：可以阅读',job).reading,'可以阅读')
 assert.equal(parseResult('{"items":[{"q":"题目已收到","choi',job).items[0].q,'题目已收到')
 assert.throws(()=>parseResult('{"analysis":[{"text":"PRIVATE"},???',job),/可读正文/)
 const cut=parseResult('{"items":[{"why":"可以阅读"},{"q":"末项问题","why":"部分解释',job,true)
 assert.equal(cut.reading,'可以阅读');assert.equal(cut.items[0].why,'部分解释')
 assert.match(cut.warning,/结尾/)
 assert.throws(()=>parseResult('<think>private only</think>',job),/可读正文/)
 assert.throws(()=>parse({reasoning_content:'PRIVATE',system:'FORBIDDEN'}),/可读正文/)
 assert.equal(edit(a=>a.pop()).count,o.count-1)
 const rec=parse(raw)
 assert.equal(JSON.stringify(rec).includes(rows[0].text.slice(0,8)),false)
 assert.notEqual(revision(rows[0].text+'!'),rec.refs[0].revision)
 assert.deepEqual(JSON.parse(JSON.stringify(rec)),rec)
 if(kind==='quiz'){
  assert.equal(long.items[0].answer,0)
  const safe=edit(a=>{delete a[0].answer;a[1].choices[1]=a[1].choices[0]})
  assert.equal(safe.items[0].answer,undefined);assert.equal(safe.items[1].answer,undefined)
  assert.equal(safe.items[2].answer,2)
  safe.state.answers={0:1,1:0,2:1};assert(redo(safe,true));assert.deepEqual(scopeFor(safe),[2])
  assert.equal(edit(a=>a[0].answer='A').items[0].answer,0)
  assert.equal(edit(a=>a[0].answer='选项B.').items[0].answer,1)
  assert.equal(edit(a=>a[0].answer=4).items[0].answer,undefined)
  // Prefix stripping & 3-option valid quiz stays gradable
  const prefixed=edit(a=>{a[0].choices=['A. 9 m','B. 6 m','C. 3 m'];a[0].answer='B'})
  assert.deepEqual(prefixed.items[0].choices,['9 m','6 m','3 m'])
  assert.equal(prefixed.items[0].answer,1)
  // Weak-marked quiz question enters redo(missed) even if answered right
  rec.state.answers={0:1,1:1,2:2};rec.state.weak={2:true}
  assert(redo(rec,true));assert.deepEqual(scopeFor(rec),[0,2]);assert.equal(rec.state.answers[1],1)
 }else if(kind==='cards'){
  assert.match(edit(a=>a[0].back=a[0].q).items[0].warning,/相同/)
  assert.equal(edit(a=>a[0].figure=['fake']).items[0].figure,undefined)
  // Three-level mastery: known / vague / again
  rec.state.mastery={0:'again',1:'known',2:'vague'}
  assert(redo(rec,true));assert.deepEqual(scopeFor(rec),[0,2])
  assert(redo(rec,false,'review'));assert.deepEqual(scopeFor(rec),[0,2]);assert.equal(rec.state.filter,'review')
  assert(redo(rec,false,'known'));assert.deepEqual(scopeFor(rec),[1]);assert.equal(rec.state.filter,'known')
  assert(redo(rec,false,'all'));assert.deepEqual(scopeFor(rec),[0,1,2])
 }else{
  const remapped=edit(a=>delete a[0].q)
  assert.deepEqual(remapped.items.map(x=>x.parent),[0,0,2,2])
  assert.match(remapped.items[0].warning,/上级/)
  assert.match(edit(a=>a.forEach(x=>x.parent=0)).warning,/关系/)
 }
 console.log('PASS',kind,'selection / evidence / schema / partial recovery / long copy / round-trip')
}

// Numbered headings without sentence punctuation remain distinct anchors even
// when extracted text contains line wraps. Never change the bytes sent.
const row={...rowsFor('quiz')[0],text:'一、比较两类交通工具的优势\n1. 第一项保留小数 3.5，并保留\n换行后半句\n（2）另一项要点\n★特别注意高温天气的条件'}
const outline=prepare(opts('quiz'),[row],[row.docId])
const parts=JSON.parse(outline.content).sources[0].lines
assert.equal(parts.length,4)
assert.equal(parts.map(x=>x.text).join(''),row.text)
for(const {ref,text} of parts){
 const {at,length}=outline.anchors.get(ref)
 assert.equal(row.text.slice(at,at+length),text)
}
console.log('PASS outline anchors, decimals and PDF wraps')

// V13 anti-over-defense checks:
// 1) Quiz stays gradable when at least one valid ref exists alongside an extra unresolvable ref (no noisy warning).
const qRows=rowsFor('quiz'), qIds=qRows.map(x=>x.docId), qJob=prepare(opts('quiz'),qRows,qIds)
const qRaw=sample('quiz')
qRaw.items[0].refs=['S1','S999']
// 2) Local quiz item with missing ref still stays gradable with gentle warning (never rejects whole set or strips answer).
qRaw.items[1].refs=['S999']
const qRes=parseResult(JSON.stringify(qRaw),qJob)
assert.equal(qRes.items[0].answer,0)
assert.equal(qRes.items[0].refs.length,1)
assert.equal(qRes.items[0].warning,undefined)
assert.equal(qRes.items[1].answer,1)
assert.equal(qRes.items[1].refs.length,0)
assert.match(qRes.items[1].warning,/原句/)
assert.equal(qRes.reference,undefined)
// 3) Short accurate definitions/formulas (<52 chars) do not trigger noisy verbatim warning.
const cRows=rowsFor('cards'), cIds=cRows.map(x=>x.docId), cJob=prepare(opts('cards'),cRows,cIds)
const cRaw=sample('cards')
cRaw.items[0].back=cRows[0].text.slice(0,42)
const cRes=parseResult(JSON.stringify(cRaw),cJob)
assert.equal(cRes.items[0].warning,undefined)
// 4) Focus containing math inequality or URL is sanitized instead of throwing format error.
const mathFocus=prepare({...opts('quiz'),focus:'重点比较 a < b 与 http://example.com 场景'},qRows,qIds)
assert(!JSON.parse(mathFocus.content).focus.includes('http://'))
console.log('PASS V13 studio anti-over-defense checks')
