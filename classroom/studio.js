// Extractive study tools. Only the output of locator() belongs in a conversation.
export function locator(r){
 const {docId,kind='file',noteId='',location,pageId='',pageIndex=-1,name}=r
 return {docId,kind,noteId,location,pageId,pageIndex,name}
}
export const modes={guide:'学习指南',mindmap:'知识导图',quiz:'专题测验',podcast:'双人复习播客'}
const cut=(s,n)=>s.length>n?s.slice(0,n-1)+'…':s
const formula=/[=∫∑∏√→≈≤≥]|\\(?:frac|int|sum|sqrt)/
function extract(row,index,query){
 const ref=' ['+(index+1)+']'
 const sentences=[...new Set(row.text.split(/(?<=[。！？；;])|\n+|(?<=\.)\s+/).map(s=>s.trim()).filter(Boolean))]
 const keys=query.toLowerCase().match(/[a-z0-9]+/g)||[]
 for(const hit of query.matchAll(/(?=([\u3400-\u9fff]{2}))/g))keys.push(hit[1])
 function score(s){
  const low=s.toLowerCase()
  return (s.length>=8?1:0)+Number(formula.test(s))*2+Number(/定理|定义|条件|因此|记作|可得|称为|等于|等价|当且仅当|必须/.test(s))*3+
   keys.reduce((n,k)=>n+(low.includes(k)?4:0),0)
 }
 const ranked=sentences.map(s=>({s,v:score(s)})).sort((a,b)=>b.v-a.v).map(x=>x.s)
 const key=ranked[0]||row.name
 const subject=key.split(/(?:是指|称为|定义为|表示|指的是|等于|[，。；：:=])/)[0].trim()
 const title=cut(subject||row.name,22)
 const equation=ranked.find(s=>formula.test(s))
 const facts=[...new Set([key,equation,...ranked].filter(Boolean))].slice(0,3)
 return {title,ref,facts,equation,key}
}

export function compose(mode,rows,query='',state={}){
 const topics=rows.map((r,i)=>extract(r,i,query))
 if(mode==='mindmap'){
  const root=cut(query||([...new Set(rows.map(r=>r.name))].length===1?rows[0].name:'课程复习'),60)
  const branches=topics.map(t=>({title:t.title+t.ref,items:t.facts.map(s=>cut(s,100))}))
  return {parts:[{w:{version:1,id:'courseMap',renderer:'mindmap',title:'知识导图',root,branches,state}}]}
 }
 if(mode==='quiz'){
  const quiz=topics.map(({title,key,ref})=>{
   const answer=key.match(/(?:是指|称为|定义为|表示|指的是|等于|[=:：])\s*([^，。；！\n]{2,32})/)?.[1]||
    key.match(/[a-zA-Z]{3,}|[\u3400-\u9fff]{2,5}/)?.[0]||key
   return {question:'回想原文，空格里应该填什么？\n'+key.replaceAll(answer,'＿＿＿')+ref,answer,explain:key+ref,title}
  })
  return {quiz,parts:[]}
 }
 if(mode==='podcast'){
  const script=topics.flatMap(({title,key,ref,facts},i)=>[
   '主播 A：'+(i?'接着看':'先来回忆')+'「'+title+'」，你能说出关键点吗？'+ref,
   '导师 B：'+cut(key,340)+ref,
   ...(facts[1]?['主播 A：还有什么值得一起记？'+ref,'导师 B：'+cut(facts[1],340)+ref]:[])
  ]).join('\n')
  return {script,parts:[{text:script}]}
 }
 const text=topics.map(({title,ref,facts,equation})=>
  '### '+title+ref+'\n'+facts.map(s=>'- '+(s===equation?'**公式 / 关系**　':'')+s+ref).join('\n')).join('\n\n')
 return {parts:[{text:(mode==='guide'?'## 考前复习提纲':'## 与问题相关的原文')+'\n\n'+text}]}
}

export function parsePodcast(script){
 return script.split(/\n/).flatMap(line=>{
  const match=line.match(/^\s*(主播\s*A|导师\s*B)\s*[:：]\s*(.+)$/)
  return match&&match[2].trim()?[{line:match[2].trim(),tutor:match[1].endsWith('B')}]:[]
 }).slice(0,60)
}
