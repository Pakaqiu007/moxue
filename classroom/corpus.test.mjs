import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import katex from 'katex'
import {normalizeMath} from './math.js'
import {physicsMath} from './physics.js'

const corpus=readFileSync(new URL('../apps/mobile/androidApp/src/androidTest/assets/coach-math-corpus.tsv',import.meta.url),'utf8')
  .trim().split(/\r?\n/).map(line=>line.split('\t'))
export async function renderCorpus(p,feed,init,ask,finish){
 const failures=[]
 for(const [index,[title,tex]] of corpus.entries()){
  try{
   const wrapped=normalizeMath('\\['+tex+'\\]')
   assert.match(wrapped,/^\\\[[\s\S]*\\\]$/)
   katex.renderToString(wrapped.slice(2,-2),{displayMode:true,trust:false,throwOnError:true,maxExpand:300})
   katex.renderToString(physicsMath(tex),{displayMode:true,trust:false,throwOnError:true,maxExpand:250})
   const bare=normalizeMath(tex)
   assert.match(bare,/^\\(?:\[[\s\S]*\\\]|\([\s\S]*\\\))$/)
   katex.renderToString(bare.slice(2,-2),{displayMode:true,trust:false,throwOnError:true,maxExpand:250})
  }catch(e){failures.push([title,index+1,e.message.slice(0,100)])}
 }
 assert.deepEqual(failures,[])
 assert.ok(corpus.length>=104)
 for(const width of [340,720]){
  await p.setViewportSize({width,height:860})
  for(const title of new Set(corpus.map(r=>r[0]))){
   const formulas=corpus.filter(r=>r[0]===title).map(r=>r[1])
   await init()
   await ask('检查'+title+'排版')
   await finish(formulas.map((tex,i)=>'第 '+(i+1)+' 式\n\n'+(width===340?'\\['+tex+'\\]':tex)).join('\n\n'))
   await p.evaluate(()=>document.fonts.ready)
   const metrics=await p.evaluate(()=>{
    const group=[...document.querySelectorAll('article.assistant .katex')]
    const m=document.querySelector('main')
    const errors=document.querySelectorAll('.katex-error,.katex .mord[style*="rgb(204, 0, 0)"]').length
    const literal=group.some(el=>/\\[a-z]|�/.test(el.querySelector('.katex-html').textContent))
    return [group.length,errors,literal,m.scrollWidth<=m.clientWidth+1,group.every(el=>el.offsetWidth>0&&el.offsetHeight>0)]
   })
   assert.deepEqual(metrics,[formulas.length,0,false,true,true],title+' '+width)
  }
 }
 await init()
 console.log('PASS: '+corpus.length+' math and physics expressions at 340px and 720px')
}
