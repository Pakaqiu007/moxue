import assert from 'node:assert/strict'
import {prepare,parseResult,redo,scopeFor,revision} from './studio-model.js'
import {sample,opts,rowsFor,skip} from './studio-fixture.mjs'
for(const kind of ['quiz','cards','map']){
 const rows=rowsFor(kind),ids=rows.map(x=>x.docId),o=opts(kind)
 const raw=sample(kind),job=prepare(o,rows,ids)
 const parse=x=>parseResult(JSON.stringify(x),job)
 assert.throws(()=>prepare(o,[...rows,skip],ids),/变化/)
 assert.throws(()=>prepare(o,[{...rows[0],text:'too little'}],ids),/不足/)
 assert.throws(()=>prepare(o,[rows[0],rows[0]],ids),/重复/)
 assert.throws(()=>prepare(o,[{...rows[0],text:'1'.repeat(24000)}],ids),/过长/)
 assert.throws(()=>parseResult('{"title":',job),/异常/)
 assert.throws(()=>parse({insufficient:true}),/不足/)
 assert.throws(()=>parse({items:[]}),/数量/)
 assert.deepEqual(JSON.parse(job.content).sources.map(s=>Object.keys(s)),[['id','lines'],['id','lines']])
 assert.equal(job.content.includes('EXCLUDED_NEVER_SEND'),false)
 const bad=f=>{let d=structuredClone(raw);f(d.items);assert.throws(()=>parse(d))}
 bad(a=>a[0].refs[0]='S99');bad(a=>a[0].refs[0]='伪造原文没有依据')
 bad(a=>a[0].why=rows[0].text);bad(a=>a[0].q='<img src=x onerror=alert(1)>')
 bad(a=>a.forEach(x=>x.refs=a[0].refs));bad(a=>a[1].q=a[0].q)
 const rec=parse(raw)
 assert.equal(JSON.stringify(rec).includes(rows[0].text.slice(0,8)),false)
 assert.notEqual(revision(rows[0].text+'!'),rec.refs[0].revision)
 assert.deepEqual(JSON.parse(JSON.stringify(rec)),rec)
 if(kind==='quiz'){
  bad(a=>a[0].answer=4);bad(a=>a[1].choices[1]=a[1].choices[0])
  rec.state.answers={0:1,1:1,2:2};assert(redo(rec,true));assert.deepEqual(scopeFor(rec),[0]);assert.equal(rec.state.answers[1],1)
 }else if(kind==='cards'){
  bad(a=>a[0].back=a[0].q);bad(a=>a[0].figure=['fake'])
  rec.state.mastery={0:'again',1:'known'};assert(redo(rec,true));assert.deepEqual(scopeFor(rec),[0])
 }else{
  bad(a=>a[0].parent=1);bad(a=>a.forEach(x=>x.parent=0))
 }
 console.log('PASS',kind,'selection / evidence / schema / refusal / round-trip')
}
