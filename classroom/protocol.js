import {diagramOps} from './diagram.js'
import {visualRules} from './visual.js'
const tutor='你是大学理工科助教。中文简明分步讲解，Markdown，数学用 $...$ 或 $$...$$。先回答问题本身。'
export const textOnly=tutor+'本轮只用文字、公式或表格作答。不要输出图片、绘图代码、JSON 或交互组件。'
const protocol = [
visualRules,
'以下格式只适用于确实需要组件时。像 ChatGPT 教学那样按需极简调度：不需要动画就不要硬加动画；只需看函数或曲面形状时用 function / surface 且不塞无关滑块；只需拖动某个参数（如截面高度 z）时在 controls 只声明该参数并设 "animate":false；只有需要演示随时间或角度连续变化时才启用动画。每个 controls 参数必须在表达式或脚本中真实使用；动画引擎自带 time 和 speed 禁止重复声明。表达式只写等号右侧。自定义组件必须 return 指令数组。生成后自行核对 JSON、数学结论和控件是否对应。',
'回答精简，不要外层 markdown 围栏。JSON 数字必须是十进制常数，不得出现 Math.PI 或算式，表达式一律为字符串。图示标注使用中文。',
'需要绘图时在说明后用独立的三个反引号加 widget 开始、三个反引号结束的代码块，内含严格 JSON。不要输出程序供用户执行。',
'每个图格式 {"version":1,"id":"短英文标识","title":"标题","renderer":"类型","expression":"数学式","animate":false,"controls":[{"id":"a","label":"中文标签","min":0,"max":5,"value":1,"step":0.1}]}。controls 与 animate 均可省略，可设 type 为 number。追问只需 {"version":1,"patch":"原id","expression":"替换表达式"}，按顶层字段覆盖。state 中是当前参数，speed 为播放倍速。不要复用不同图的id。',
'知识导图用 mindmap，root 为 1–60 字主题，branches 为 1–12 个 {"title":"分支（最多48字）","items":["要点（每条最多100字，每组1–6条）"]}，引用用 [编号]。无需 controls。',
'优先使用与数学概念对应的专用 renderer：面积和黎曼和选 integral，线性变换用 matrix，旋转体选 washer，阶跃控制选 pid。通用 function 和 geometry 仅用于没有专用类型的场景。',
'类型及字段：polar 用 theta 表示极角，expression 是 r 的表达式，自动生成角度滑块、射线、轨迹。function 用 x，parametric 用 t 并给 xExpr 和 expression(y)。可选 from,to,scale(视野半径),aux(辅助函数 y=f(x))。运算仅限数字、pi、e、英文字母参数、+-*/^、sin cos tan asin acos atan exp log sqrt abs floor ceil，显式乘号，不能写等号。',
'integral 用 expression=f(x),from,to,n，自动求黎曼和。matrix 用 matrix:[a,b,c,d] 实数四元数组，自动编辑和动画。surface 用 expression=f(x,y)。washer 绕x轴，expression为外半径函数，inner为内半径函数，from,to。pid 参数 kp,ki,kd,mass,damping,stiffness，模型 m y″+d y′+k y=u，单位负反馈，阶跃，微分作用于测量。以上自带参数不用重复设 controls。chart 提供 data 数字数组。geometry 提供 points:[[x,y],...]可拖动。steps 提供 steps 字符串数组。',
'其余物理、几何、截面、任意新内容用 custom，提供 js 字符串（可选简短 html/css，无文字说明时省略 html）。js 是 QuickJS 函数体，只有参数 p(controls值),t(秒),point([画布点击x,y]),Math。每帧返回指令数组（画布 600×340），支持：["line",x1,y1,x2,y2,"#rrggbb",线宽]、["circle",x,y,r,"#rrggbb"]、["ellipse",cx,cy,rx,ry,旋转角,"#描边","#填充"]、["poly",[[x1,y1],[x2,y2],...],"#描边","#填充"]、["rect",x,y,w,h,"#描边","#填充"]、["text",x,y,"文字","#rrggbb"]。画椭圆/截面优先用 ellipse 和 poly，简洁高效。若只靠滑块交互不需时间推进，不要在 js 里用 t 并设 "animate":false。无 DOM 和网络。'
].join('\n')
export const system=tutor+'自动选择文字、静态图或交互演示。先判断这次是否真的需要图。识别图片、看到上一次图形都不代表必须画图。\n'+protocol
export const illustration=tutor+'这次只配一张静态图，用下列 widget 绘图，presentation 设 still。不要播放、动画、拖动、控制条，解释紧扣图。精确数学图用专用类型，示意图优先 diagram，勿用 Markdown 图片链接。\n'+protocol
export const demonstration=tutor+'用户选择了动态演示。请在解释后附一个能操作的教学组件，presentation 设 interactive。只给与本题有关的控件。\n'+protocol
const names='sin cos tan asin acos atan exp log sqrt abs floor ceil'.split(' ')
const goodId=s=>typeof s==='string'&&/^[A-Za-z][A-Za-z0-9_]{0,31}$/.test(s)&&!(s in Object.prototype)
export function parse(src,vars=[]){
 if(typeof src!=='string'||src.length>240)throw Error('表达式长度异常')
 const a=src.replaceAll('θ','theta').replaceAll('π','pi').match(/\d*\.?\d+(?:[Ee][+-]?\d+)?|[A-Za-z]\w*|[^\s]/g)||[]
 let i=0
 function expr(level=0){
  const v=a[i++];let f
  if(v==='('){f=expr();if(a[i++]!==')')throw Error('缺少括号')}
  else if(v==='-'||v==='+'){const r=expr(3);f=p=>v==='-'?-r(p):r(p)}
  else if(names.includes(v)&&a[i]==='('){const r=expr(4);f=p=>Math[v](r(p))}
  else if(v==='pi'||v==='e'||Number.isFinite(+v)){const n=v==='pi'?Math.PI:v==='e'?Math.E:+v;f=()=>n}
  else if(vars.includes(v)&&goodId(v))f=p=>p[v]
  else throw Error('未知符号 '+v)
  while(i<a.length){
   const op=a[i], prec=['+','-'].includes(op)?1:['*','/'].includes(op)?2:op==='^'?3:0
   if(!prec||prec<level)break
   i++;const l=f,r=expr(prec+(op==='^'?0:1))
   f=p=>op==='+'?l(p)+r(p):op==='-'?l(p)-r(p):op==='*'?l(p)*r(p):op==='/'?l(p)/r(p):Math.pow(l(p),r(p))
  }return f
 }
 const f=expr();if(i!==a.length)throw Error('表达式多余字符');return f
}
export function validate(raw,prev={}){
 const fail=()=>{throw Error('组件格式不符合 v1')}
 if(!raw||typeof raw!=='object'||JSON.stringify(raw).length>40000)fail()
 if(raw.patch){
  if(typeof raw.patch!=="string"||!Object.hasOwn(prev,raw.patch))fail()
  const old=prev[raw.patch]
  raw={...old,...raw,id:raw.patch,state:{...old.state,...raw.state,...(raw.speed!=null?{speed:raw.speed}:{})}}
  delete raw.patch
 }
 if(Array.isArray(raw.controls)){
  const speed=raw.controls.find(c=>c?.id==='speed')
  if(speed)raw={...raw,speed:speed.value,controls:raw.controls.filter(c=>c?.id!=='speed'),state:{...raw.state,speed:speed.value}}
 }
 if(typeof raw.expression==='string')raw={...raw,expression:raw.expression.replace(/^\s*(?:[rzy]|f\s*\(\s*x\s*\))\s*=\s*/,'')}
 const {version=1,id='plot',renderer:r,title='图解',controls=[],state={},expression,xExpr,aux,inner,points,steps,data,matrix,html,css,js,animate}=raw
 if(animate!==undefined&&typeof animate!=='boolean')fail()
 if(!(typeof id==="string"&&/^[A-Za-z][A-Za-z0-9_-]{0,63}$/.test(id)&&!(id in Object.prototype))||version!==1||typeof title!=='string'||title.length>100||!('polar function parametric integral matrix surface washer pid chart geometry steps custom formula mindmap diagram'.split(' ').includes(r)))fail()
 if(raw.presentation!==undefined&&!['still','interactive'].includes(raw.presentation))fail()
 if(raw.adjust!==undefined&&(!Array.isArray(raw.adjust)||raw.adjust.length>12||!raw.adjust.every(goodId)))fail()
 if(r==='diagram')return {version,id,title:raw.title||'示意图',renderer:r,presentation:'still',ops:diagramOps(raw.ops),controls:[],state:{}}
 if(r==='formula'&&(typeof raw.latex!=='string'||raw.latex.length>1500))fail()
 if(!Array.isArray(controls)||controls.length>12||!state||typeof state!=='object'||Array.isArray(state))fail()
 const num=x=>Number.isFinite(x)&&Math.abs(x)<=1e6
 const vars=['x','y','t','theta']
 for(const c of controls){
  if(!goodId(c.id)||vars.includes(c.id)||['time','speed','pitch','yaw','pi','e','radiusFactor'].includes(c.id)||![c.min,c.max,c.value,c.step??.01].every(num)||c.min>=c.max||c.value<c.min||c.value>c.max||(c.step??.01)<=0)fail()
  if(c.label!==undefined&&(typeof c.label!=='string'||c.label.length>24))fail()
  vars.push(c.id)
 }
 for(const key of ['scale','speed','from','to','kp','ki','kd','mass','damping','stiffness','n'])if(raw[key]!==undefined&&!num(raw[key]))fail()
 if((raw.scale??1)<=0||(raw.mass??1)<=0)fail()
 if(['polar','function','parametric','integral','surface','washer'].includes(r))parse(expression,vars)
 if(r==='parametric')parse(xExpr,vars)
 if(aux!=null)parse(aux,vars)
 if(inner!=null)parse(inner,vars)
 const arr=(a,n)=>Array.isArray(a)&&a.length>0&&a.length<=n
 if(r==='mindmap'){
  const label=(x,n)=>typeof x==='string'&&x.trim()&&x.length<=n
  if(!label(raw.root,60)||!arr(raw.branches,12)||controls.length)fail()
  const branches=raw.branches.map(b=>{
   if(!label(b?.title,48)||!arr(b.items,6)||!b.items.every(x=>label(x,100)))fail()
   return {title:b.title,items:[...b.items]}
  })
  const {focus=0,panX=0,panY=0}=state
  if(!Number.isInteger(focus)||focus<0||focus>branches.length||!num(panX)||!num(panY))fail()
  return {version,id,title,renderer:r,...(raw.presentation?{presentation:raw.presentation}:{}),root:raw.root,branches,controls:[],state:{focus,panX,panY}}
 }
 if(r==='geometry'&&(!arr(points,100)||!points.every(p=>arr(p,2)&&p.length===2&&p.every(num))))fail()
 if(r==='chart'&&(!arr(data,1000)||!data.every(num)))fail()
 if(r==='matrix'&&matrix&&(!arr(matrix,4)||matrix.length!==4||!matrix.every(num)))fail()
 if(r==='steps'&&(!arr(steps,80)||!steps.every(x=>typeof x==='string')))fail()
 if(r==='custom'&&[js,html??'',css??''].some(x=>typeof x!=='string'||x.length>16000))fail()
 const clean={}
 for(const [k,v] of Object.entries(state))if(goodId(k)&&num(v))clean[k]=v
 return {...raw,id,title,version,controls,state:clean}
}
export function blocks(text,previous={}){
 text=text.replace(/\x60{3}markdown\s*\n(\x60{3}(?:widget|json)[\s\S]*?\x60{3})\s*\n\x60{3}/g,'$1')
 let parts=[],last=0
 const read=s=>{try{
  // Only repair numeric constants in known numeric fields. No JS source is executed.
  let raw
  try{raw=JSON.parse(s)}catch{
   raw=JSON.parse(s.replace(/("(?:from|to|min|max|value|step)"\s*:\s*)(-?[\d.]+\s*\*\s*)?(?:Math\.PI|pi|π)(?=\s*[,}])/g,
    (_,key,k)=>key+String(Math.PI*(k?parseFloat(k):1))))
  }
  const w=validate(raw,previous);previous[w.id]=w;parts.push({w})
 }catch(e){parts.push({error:e.message.slice(0,110),source:s})}}
 if(/^\s*\{/.test(text)&&/"(?:renderer|patch)"\s*:/.test(text)){read(text);return parts}
 const re=/\x60{3}(widget|interactive_widget|json)\s*\n?([\s\S]*?)\x60{3}/gi
 for(const m of text.matchAll(re)){
  if(m[1]==='json'&&!/"(renderer|patch)"\s*:/.test(m[2]))continue
  parts.push({text:text.slice(last,m.index)});read(m[2]);last=m.index+m[0].length
 }
 parts.push({text:text.slice(last)});return parts
}
export function response(p){
 const dt=.005,N=4000,y=[0];let v=0,I=0,peak=0,last=0
 for(let i=1;i<=N;i++){
  const z=y[i-1],e=1-z;I+=dt*e
  v+=dt*(p.kp*e+p.ki*I-(p.kd+p.damping)*v-p.stiffness*z)/p.mass
  y.push(z+v*dt);peak=Math.max(peak,y[i]);if(Math.abs(y[i]-1)>.02)last=i
  if(!Number.isFinite(y[i])||Math.abs(y[i])>1e5)throw Error('数值发散，请调整增益')
 }
 return {y,peak,last,error:1-y[N]}
}
