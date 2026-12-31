import variant from '@jitl/quickjs-wasmfile-release-sync'
import {newQuickJSWASMModuleFromVariant,newVariant} from 'quickjs-emscripten-core'
const engine=newQuickJSWASMModuleFromVariant(newVariant(variant,{wasmBinary:Uint8Array.from(atob(WASM),x=>x.charCodeAt(0)).buffer}))
self.onmessage=async({data:{body,args}})=>{
 try{
  const lib=await engine,until=Date.now()+280
  // Disposable QuickJS realm. Only serialized numeric inputs cross this boundary.
  const wrapped='JSON.stringify((function(p,t,point){"use strict";\n'+body+'\n})(...'+JSON.stringify(args)+'))'
  const out=lib.evalCode(wrapped,{memoryLimitBytes:12*1024*1024,maxStackSizeBytes:256*1024,shouldInterrupt:()=>Date.now()>until})
  if(typeof out!=='string')throw Error('脚本未返回绘制指令数组')
  if(out.length>480000){
   // Salvage prefix if output is large instead of blanking out the whole canvas.
   const parsed=JSON.parse(out)
   if(Array.isArray(parsed)){postMessage({ops:parsed.slice(0,2200),truncated:true});return}
   throw Error('返回数据过大')
  }
  const parsed=JSON.parse(out)
  if(!Array.isArray(parsed))throw Error('返回值必须是绘制指令数组')
  postMessage({ops:parsed.slice(0,2200),truncated:parsed.length>2200})
 }catch(e){
  const msg=String(e?.message||e||'执行失败')
  const reason=/interrupt|timeout/i.test(msg)?'计算超时，已自动停止':/memory|stack/i.test(msg)?'超出内存限制，已停止':'脚本语法或运行错误 · '+msg.slice(0,60)
  postMessage({error:reason})
 }
}
