const tutor='你是大学理工科助教。中文简明分步讲解，Markdown，数学用 $...$ 或 $$...$$。先回答问题本身。'
export const textOnly=tutor+'本轮只用文字、公式或表格作答。不要输出图片、绘图代码、JSON 或交互组件。'
const protocol = [
'以下格式只适用于确实需要组件时。三维函数优先 surface。每个 controls 参数必须在表达式中真实使用；动画引擎自带 time 和 speed 禁止重复声明。表达式只写等号右侧。自定义组件必须 return 指令数组。生成后自行核对 JSON、数学结论和控件是否对应。',
'回答精简，不要外层 markdown 围栏。JSON 数字必须是十进制常数，不得出现 Math.PI 或算式，表达式一律为字符串。绘曲线优先添加可调系数和滑块。图示标注使用中文。',
'需要绘图时在说明后用独立的三个反引号加 widget 开始、三个反引号结束的代码块，内含严格 JSON。不要输出程序供用户执行。',
'每个图格式 {"version":1,"id":"短英文标识","title":"标题","renderer":"类型","expression":"数学式","controls":[{"id":"a","min":0,"max":5,"value":1,"step":0.1}]}。controls 可省，可设 type 为 number。追问只需 {"version":1,"patch":"原id","expression":"替换表达式"}，按顶层字段覆盖。state 中是当前参数，speed 为播放倍速。不要复用不同图的id。',
'优先使用与数学概念对应的专用 renderer：面积和黎曼和选 integral，线性变换用 matrix，旋转体选 washer，阶跃控制选 pid。通用 function 和 geometry 仅用于没有专用类型的场景。',
'类型及字段：polar 用 theta 表示极角，expression 是 r 的表达式，自动生成角度滑块、射线、轨迹。function 用 x，parametric 用 t 并给 xExpr 和 expression(y)。可选 from,to,scale(视野半径),aux(辅助函数 y=f(x))。运算仅限数字、pi、e、英文字母参数、+-*/^、sin cos tan asin acos atan exp log sqrt abs floor ceil，显式乘号，不能写等号。',
'integral 用 expression=f(x),from,to,n，自动求黎曼和。matrix 用 matrix:[a,b,c,d] 实数四元数组，自动编辑和动画。surface 用 expression=f(x,y)。washer 绕x轴，expression为外半径函数，inner为内半径函数，from,to。pid 参数 kp,ki,kd,mass,damping,stiffness，模型 m y″+d y′+k y=u，单位负反馈，阶跃，微分作用于测量。以上自带参数不用重复设 controls。chart 提供 data 数字数组。geometry 提供 points:[[x,y],...]可拖动。steps 提供 steps 字符串数组。',
'其余物理、几何、任意新内容用 custom，提供 html 静态安全标签、css 简单样式、js 字符串。js 是 QuickJS 函数体，只有参数 p(controls值),t(秒),point([画布点击x,y]),Math。每帧返回数组，每项为 ["line",x1,y1,x2,y2,"#rrggbb"]、["circle",x,y,r,"#rrggbb"] 或 ["text",x,y,"文字"]，画布600×340。无DOM和网络。'
].join('\n')
const toolProtocol='软件动作只在用户明确要求你替他操作笔记时使用。识别背诵重点时可调用 create_study_covers。它只能根据当前附件或当前页面内容给出最多24个页面归一化遮挡框，x、y、width、height 都在 0 到 1 之间，并附 reason。不要臆造页面没有的区域。普通讲题、问答或只要求建议时不要调用。动作会在本机页面上生成可撤销的背诵遮挡。'
export const system=tutor+'默认只给文字和公式。解题、计算、证明、检查步骤、识别图片或普通追问都不配图。看到题图或之前的组件也不代表需要新图。仅在用户明确要求绘图、演示、修改已有组件，或必须观察动态变化才能理解时，才附一个必要的组件。拿不准时不画图。\n'+protocol+'\n'+toolProtocol
export const demonstration=tutor+'用户选择了动态演示。请在解释后附一个能操作的教学组件。\n'+protocol+'\n'+toolProtocol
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
 const {version=1,id='plot',renderer:r,title='交互探索',controls=[],state={},expression,xExpr,aux,inner,points,steps,data,matrix,html,css,js}=raw
 if(!(typeof id==="string"&&/^[A-Za-z][A-Za-z0-9_-]{0,63}$/.test(id)&&!(id in Object.prototype))||version!==1||typeof title!=='string'||title.length>100||!('polar function parametric integral matrix surface washer pid chart geometry steps custom formula'.split(' ').includes(r)))fail()
 if(r==='formula'&&(typeof raw.latex!=='string'||raw.latex.length>1500))fail()
 if(!Array.isArray(controls)||controls.length>12||!state||typeof state!=='object'||Array.isArray(state))fail()
 const num=x=>Number.isFinite(x)&&Math.abs(x)<=1e6
 const vars=['x','y','t','theta']
 for(const c of controls){
  if(!goodId(c.id)||vars.includes(c.id)||['time','speed','pitch','yaw','pi','e','radiusFactor'].includes(c.id)||![c.min,c.max,c.value,c.step??.01].every(num)||c.min>=c.max||c.value<c.min||c.value>c.max||(c.step??.01)<=0)fail()
  vars.push(c.id)
 }
 for(const key of ['scale','speed','from','to','kp','ki','kd','mass','damping','stiffness','n'])if(raw[key]!==undefined&&!num(raw[key]))fail()
 if((raw.scale??1)<=0||(raw.mass??1)<=0)fail()
 if(['polar','function','parametric','integral','surface','washer'].includes(r))parse(expression,vars)
 if(r==='parametric')parse(xExpr,vars)
 if(aux!=null)parse(aux,vars)
 if(inner!=null)parse(inner,vars)
 const arr=(a,n)=>Array.isArray(a)&&a.length>0&&a.length<=n
 if(r==='geometry'&&(!arr(points,100)||!points.every(p=>arr(p,2)&&p.length===2&&p.every(num))))fail()
 if(r==='chart'&&(!arr(data,1000)||!data.every(num)))fail()
 if(r==='matrix'&&matrix&&(!arr(matrix,4)||matrix.length!==4||!matrix.every(num)))fail()
 if(r==='steps'&&(!arr(steps,80)||!steps.every(x=>typeof x==='string')))fail()
 if(r==='custom'&&[js,html??'',css??''].some(x=>typeof x!=='string'||x.length>16000))fail()
 const clean={}
 for(const [k,v] of Object.entries(state))if(goodId(k)&&num(v))clean[k]=v
 return {...raw,id,title,version,controls,state:clean}
}
export function validateAction(raw){
 if(!raw||raw.type!=="create_study_covers"||!Array.isArray(raw.boxes)||raw.boxes.length<1||raw.boxes.length>24)throw Error("背诵遮挡动作格式不符合要求")
 const boxes=raw.boxes.map(b=>{
  if(!b||!["x","y","width","height"].every(k=>Number.isFinite(b[k]))||b.x<0||b.y<0||b.width<=.012||b.height<=.012||b.x>1||b.y>1||b.x+b.width>1.01||b.y+b.height>1.01)throw Error("遮挡框超出页面范围")
  return {x:+b.x.toFixed(5),y:+b.y.toFixed(5),width:+b.width.toFixed(5),height:+b.height.toFixed(5),reason:String(b.reason||"背诵重点").slice(0,80)}
 })
 return {type:raw.type,title:String(raw.title||"AI 背诵重点").slice(0,80),boxes}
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
 }const actions=/\x60{3}action\s*\n?([\s\S]*?)\x60{3}/gi
 for(const m of text.matchAll(actions)){
  parts.push({text:text.slice(last,m.index)});try{parts.push({action:validateAction(JSON.parse(m[1]))})}catch(e){parts.push({error:e.message.slice(0,110),source:m[1]})};last=m.index+m[0].length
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

