// Retain normal teaching text and user-requested code. Internal tool and review envelopes
// are never copied into a text block, even when a stream ends in the middle of a field.
const safeKeys=new Set(['text','answer','summary','description','detail','explanation','feedback','content','tip','shortTip','hint','question','observed','mistake','fix','caption','conclusion','solution','finalAnswer','rule','expected','suggestion','message','tutorial','label'])
const groups=new Set(['steps','items','hints','errors','evidence','result','parts'])
const internal=/^(?:analysis|reasoning(?:_content)?|思考过程|内部推理|system|debug|trace|tool_calls|prompt|usage|metadata|api[_ -]?key)\s*[:：]/i
const fence='\x60\x60\x60'
export function cleaned(raw){
 return String(raw||'').replace(/<(think|thinking|reasoning|analysis)(?:\s[^>]*)?>[\s\S]*?(?:<\/\1\s*>|$)/gi,'')
  .replace(/(?:sk-[a-zA-Z0-9_-]{12,}|\bBearer\s+[a-zA-Z0-9._~-]{6,})/gi,'[凭据已隐藏]')
  .replace(/\u0000/g,'').split('\n').filter(line=>!internal.test(line.trim())).join('\n')
}
export function readableFields(source){
 const s=cleaned(source), found=new Set()
 function take(v,key='',depth=0){
  if(depth>6 || found.size>32)return
  if(typeof v==='string' && (safeKeys.has(key)||groups.has(key))){
   const t=cleaned(v).trim()
   if(t && !/^\s*(?:\{|\[\s*\{|<script|data:image|https?:)/i.test(t))found.add(t.slice(0,5000))
  }else if(Array.isArray(v))v.slice(0,40).forEach(x=>take(x,key,depth+1))
  else if(v && typeof v==='object')for(const [k,value] of Object.entries(v))
   if(safeKeys.has(k)||groups.has(k))take(value,k,depth+1)
 }
 const body=s.slice(s.indexOf('{'),s.lastIndexOf('}')+1)
 try{take(JSON.parse(body))}
 catch{
  for(const m of s.matchAll(/"([a-zA-Z_]+)"\s*:\s*("(?:[^"\\]|\\.)*")/g)){
   if(safeKeys.has(m[1]))try{take(JSON.parse(m[2]),m[1])}catch{}
  }
  const tail=s.match(/"([a-zA-Z_]+)"\s*:\s*"([^"{}]{2,4000})$/)
  if(tail)take(tail[2],tail[1])
 }
 return [...found].join('\n\n').slice(0,18000)
}
export function classroomText(raw,question='',final=true){
 const s=cleaned(raw)
 if(/(?:编程|源码|代码|程序|json|javascript|python|html|kotlin|debug|c\+\+)/i.test(question))return s
 const mixed=s.replace(/(?:\x60{3}(?:json|review)\s*)?\{\s*"(?:text|steps|answer|summary|question|thought|analysis|reasoning|reasoning_content|review|suggestion|feedback|explanation|detail|hint|content|response|output|mistake)"\s*:[\s\S]*?(?:\n\x60{3}|$)/gi,m=>readableFields(m))
 if(/^\s*(?:\x60{3}json\s*)?\{\s*"[a-z][\w_]*"\s*:/i.test(mixed))return readableFields(mixed)
 if(!final&&mixed.trimStart().startsWith(fence+'json'))return ''
 return mixed
}
