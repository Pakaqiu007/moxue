import variant from '@jitl/quickjs-wasmfile-release-sync'
import {newQuickJSWASMModuleFromVariant,newVariant} from 'quickjs-emscripten-core'
const engine=newQuickJSWASMModuleFromVariant(newVariant(variant,{wasmBinary:Uint8Array.from(atob(WASM),x=>x.charCodeAt(0)).buffer}))
self.onmessage=async({data:{body,args}})=>{
 try{
  const lib=await engine,until=Date.now()+75
  // Disposable QuickJS realm. Only serialized numeric inputs cross this boundary.
  const out=lib.evalCode('JSON.stringify((function(p,t,point){"use strict";'+body+'\n})(...'+JSON.stringify(args)+'))',{memoryLimitBytes:8*1024*1024,maxStackSizeBytes:256*1024,shouldInterrupt:()=>Date.now()>until})
  if(typeof out!=='string'||out.length>220000)throw Error()
  postMessage(JSON.parse(out))
 }catch{postMessage(null)}
}


