// Only visible study text enters the archive. Never use the raw response as
// a fallback for a failed JSON parse, and never evaluate model markup.
const privateTags=/<(think|thinking|analysis|reasoning|script|style|iframe|object|svg)\b[^>]*>[\s\S]*?(?:<\/\1\s*>|$)/gi
function stripHidden(s){
 return s.replace(privateTags,'')
  .replace(/^[\s\S]*?<\/(?:think|thinking|analysis|reasoning)\s*>/i,'')
  .replace(/^[ \t]*(?:思考过程|内部推理|隐藏推理|chain of thought|reasoning_content|analysis|thinking)[ \t]*[:：][\s\S]*?(?:^[ \t]*(?:最终答案|正文|final answer)[ \t]*[:：]|(?![\s\S]))/gim,'')
  .replace(/\x60{3}(?:javascript|js|tsx?|html|widget|think|analysis|reasoning|css|python)\b[\s\S]*?(?:\x60{3}|$)/gi,'')
}
export function readable(value){
 if(typeof value!=='string')return ''
 const s=stripHidden(value).replace(/<br\s*\/?>/gi,'\n').replace(/<\/?[a-z!][^>]*>/gi,'')
  .replace(/[\u0000-\u0008\u000b-\u001f]/g,'').replace(/\x60{3}(?:json|text|markdown)?/gi,'')
  .replace(/\b(?:https?:\/\/|javascript:|data:)[^\s]+/gi,'').trim()
 if(/^[{[]\s*["{[]|["'](?:items|refs|reasoning_content|system|choices|answer|parent|why)["']\s*:/i.test(s))return ''
 return s
}
export function firstText(...values){
 for(const value of values){
  const text=readable(value)
  if(text)return text
 }
 return ''
}

// Repair only structural suffixes, never synthesize missing answers or sources.
// For a malformed middle item, recover individually parseable objects as notes.
function recoverJSON(text){
 const stack=[],fragments=[]
 let quoted=false,escape=false,keyStart=-1
 for(let i=0;i<text.length;i++){
  const c=text[i]
  if(quoted){
   if(escape)escape=false
   else if(c==='\\')escape=true
   else if(c==='"')quoted=false
   continue
  }
  if(c==='"'){
   quoted=true
   let before=i-1
   while(before>=0&&/\s/.test(text[before]))before--
   keyStart=stack.at(-1)?.close==='}'&&text[before]!==':'?i:-1
  }else if(c==='{'||c==='['){
   const list=c==='['&&(!stack.length||stack.length===1&&/"(?:items|questions|cards|nodes)"\s*:\s*$/.test(text.slice(Math.max(0,i-48),i)))
   stack.push({close:c==='{'?'}':']',start:i,list})
  }
  else if(c==='}'||c===']'){
   const frame=stack.pop()
   if(!frame||frame.close!==c)break
   if(!stack.length){
    try{return JSON.parse(text.slice(0,i+1))}catch{break}
   }
   if(c==='}'&&stack.length<=2&&stack.at(-1).list){
    try{fragments.push(JSON.parse(text.slice(frame.start,i+1)))}catch{}
   }
  }
 }
 if(stack.length&&stack.length<=40){
  if(quoted&&keyStart>=0){
   text=text.slice(0,keyStart)
   quoted=false
  }
  let repaired=quoted?text.replace(/\\(?:u[\da-f]{0,3})?$/i,'')+'"':text.trimEnd().replace(/,$/,'').replace(/:$/,':null')
  repaired+=stack.reverse().map(f=>f.close).join('')
  try{return JSON.parse(repaired)}catch{}
 }
 return {items:fragments}
}
export function recoverResult(raw){
 const source=stripHidden(raw).trim().replace(/^\x60{3}(?:json|markdown|text)?\s*/i,'').replace(/\x60{3}\s*$/,'').trim()
 let data,partial=false
 try{data=JSON.parse(source)}catch{
  const start=source.search(/[{[]\s*(?:"|{|[}\]])/)
  if(start<0){
   if(/^(?:\{|\[\s*$)/.test(source))return {data:{},partial:true}
   return {data:{text:readable(source)},partial:false}
  }
  data=recoverJSON(source.slice(start))
  partial=true
  const prelude=readable(source.slice(0,start))
  if(prelude&&typeof data==='object'&&data&&!Array.isArray(data))data.prelude=prelude
 }
 if(Array.isArray(data))data={items:data}
 if(typeof data==='string')data={text:data}
 if(!data||typeof data!=='object')data={}
 return {data,partial}
}
export function prose(x){
 if(typeof x==='string')return readable(x)
 if(!x||typeof x!=='object')return ''
 // Explicit allowlist. Unknown metadata, reasoning and nested objects are not display text.
 return [...new Set([x.prelude,x.summary,x.text,x.body,x.content,x.description,x.message,x.explanation,x.why,x.back,x.answer].map(readable).filter(Boolean))].join('\n')
}
