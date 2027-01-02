import {build} from 'esbuild'
import fs from 'node:fs'
const root='../apps/mobile/androidApp/src/main/assets/classroom/'
fs.mkdirSync(root,{recursive:true})
async function bundle(file,defs){
 return (await build({entryPoints:[file],bundle:true,write:false,minify:true,target:'chrome100',define:{'import.meta.url':JSON.stringify('https://local.invalid/worker.js'),...defs},legalComments:'inline'})).outputFiles[0].text
}
const worker=await bundle('worker.js',{WASM:JSON.stringify(fs.readFileSync('node_modules/@jitl/quickjs-wasmfile-release-sync/dist/emscripten-module.wasm','base64'))})
const code=await bundle('app.js',{WORKER_CODE:JSON.stringify(worker)})
const css=fs.readFileSync('node_modules/katex/dist/katex.min.css','utf8').replace(/url\((['"]?)(fonts\/[^)'" ]+)\1\)/g,(_,q,p)=>'url(data:font/woff2;base64,'+fs.readFileSync('node_modules/katex/dist/'+p,'base64')+')')
const html=fs.readFileSync('index.html','utf8').replace('/*css*/',()=>css+fs.readFileSync('style.css','utf8')+fs.readFileSync('resource-hub.css','utf8')).replace('/*bundle*/',()=>code.replace(/<\/script/gi,'<\\/script'))
fs.writeFileSync(root+'index.html',html)
const licenses=['katex','html2canvas','dompurify','marked','quickjs-emscripten-core','@jitl/quickjs-wasmfile-release-sync'].map(n=>{
 const path='node_modules/'+n+'/'
 const name=fs.readdirSync(path).find(f=>/^licen[sc]e/i.test(f))
 return n+'\n'+(name?fs.readFileSync(path+name,'utf8'):JSON.parse(fs.readFileSync(path+'package.json')).license)
})
fs.writeFileSync(root+'NOTICE.txt',licenses.join('\n\n'))
console.log(html.length)
