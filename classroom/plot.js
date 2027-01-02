import {parse,response} from './protocol.js'
import clean from 'dompurify'
import {visualControls} from './visual.js'
import {drawDiagram} from './diagram.js'
export function el(tag,parent,text,cls){
 const a=document.createElement(tag);if(text!=null)a.textContent=text
 if(cls)a.className=cls;parent?.append(a);return a
}
export function button(parent,label,action){const b=el('button',parent,label);b.onclick=action;return b}
const primary='#2563eb',blue='#0ea5e9',red='#ea580c',grid='#edf0f4'
const {PI,cos,sin,sqrt,min,max,abs}=Math, tau=2*PI
const fmt=x=>Number.isFinite(x)?String(+x.toFixed(4)):'无定义'
const clamp=(x,a,b)=>max(a,min(b,x))
const safeColor=(x,fallback=primary)=>typeof x==='string'&&(/^(?:#[0-9a-f]{3,4}|#[0-9a-f]{6}|#[0-9a-f]{8})$/i.test(x)||/^rgba?\(\s*\d{1,3}\s*,\s*\d{1,3}\s*,\s*\d{1,3}(?:\s*,\s*(?:0|1|0?\.\d+))?\s*\)$/i.test(x))?x:fallback

export function plot(box,w,save=()=>{}){
 if(w.renderer==='diagram')return drawDiagram(box,w)
 if(w.renderer==='mindmap')return mindmap(box,w,save)
 const still=w.presentation==='still'
 const adjustable=id=>!still&&(!w.adjust?.length||w.adjust.includes(id))
 const r=w.renderer,p=w.state,defaults={},fields={},vars=['x','y','theta','t',...w.controls.map(c=>c.id)]
 const compile=s=>s?parse(s,vars):()=>0
 const F=compile(['polar','parametric','function','surface','washer','integral'].includes(r)?w.expression:null),G=compile(w.xExpr||w.inner),H=compile(w.aux)
 const polar=r==='polar',integral=r==='integral',washer=r==='washer',custom=r==='custom',surface=r==='surface'
 const start=w.from??(integral||polar||washer||r==='parametric'?0:-4),end=w.to??(integral||washer?2:polar||r==='parametric'?tau:4)
 const scale=clamp(w.scale??(polar?2.5:4),.001,1e4)
 const stage=el('div',box,null,'stage')
 if(!still&&custom&&(w.html||'').trim()){
  const root=el('div',stage).attachShadow({mode:'open'})
  const style=el('style',root)
  style.textContent=(w.css||'').split('}').map(s=>/^ *[a-z.][a-z0-9 -]*\{[a-z0-9:#% ;.-]+\s*$/i.test(s)&&!/position|transform|animation|url|filter|shadow|transition|behavior/i.test(s)?s+'}':'').join('')
  el('div',root).innerHTML=clean.sanitize(w.html||'',{ALLOWED_TAGS:['p','span','strong','b','div','small','em','br','sub','sup'],ALLOWED_ATTR:['class']})
 }
 const cv=el('canvas',stage),o=el('output',stage),ctx=cv.getContext('2d')
 cv.setAttribute('aria-label',w.title)
 cv.width=1200;cv.height=680;ctx.scale(2,2);ctx.lineCap='round';ctx.lineJoin='round';ctx.font='15px system-ui,sans-serif'
 const panel=el('div',box,null,'controls')
 function field(id,label,low,high,value,step=.01,number=false){
  defaults[id]=value;p[id]=clamp(p[id]??value,low,high)
  if(!adjustable(id))return
  const row=el('label',panel,label),input=el('input',row),v=el('span',row)
  input.dataset.param=id
  input.type=number?'number':'range';input.min=low;input.max=high;input.step=step
  input.oninput=()=>{if(input.value!==''){p[id]=clamp(+input.value,low,high);v.textContent=number?'':fmt(p[id]);draw();save()}}
  fields[id]=()=>{input.value=p[id];v.textContent=number?'':fmt(p[id])}
 }
 const controls=visualControls(w)
 for(const c of controls)field(c.id,c.label||c.id,c.min,c.max,c.value,c.step??.01,c.type==='number')
 if(polar&&!controls.length)p.radiusFactor=clamp(p.radiusFactor??1,.1,3)
 if(integral){const extent=max(scale,abs(start),abs(end));field('a','下限',-extent,extent,start);field('b','上限',-extent,extent,end);field('n','矩形数',1,300,w.n??12,1)}
 if(r==='matrix')Array.from('abcd').forEach((k,i)=>{
  const n=(w.matrix||[1,1,0,1])[i],extent=max(10,abs(n))
  field(k,k,-extent,extent,n,.1,true)
 })
 if(r==='pid'){
  Object.assign(p,{mass:w.mass??1,damping:w.damping??1,stiffness:w.stiffness??1})
  for(const [id,l,d] of [['kp','Kp',3],['ki','Ki',1],['kd','Kd',.5]])field(id,l,0,30,w[id]??d,.05)
  if(!still)el('small',panel,p.mass+'y″ + '+p.damping+'y′ + '+p.stiffness+'y = u · 单位阶跃负反馈，步长 5 ms，±2% 调节带')
 }

 // Adaptive animation & control visibility: only show time/play when the visual actually evolves over time.
 const exprHasT=/(?:^|[^a-zA-Z0-9_])t(?![a-zA-Z0-9_])/.test([w.expression,w.xExpr,w.aux,w.inner].join(' '))
 const jsStripped=custom?(w.js||'').replace(/\/\/[^\n]*|\/\*[\s\S]*?\*\/|'[^']*'|"[^"]*"/g,''):''
 const jsHasT=custom&&/(?:^|[^.\w$])t(?![\w$])/.test(jsStripped)
 const evolves=polar||r==='parametric'||r==='matrix'||washer||r==='steps'||((r==='function'||surface)&&exprHasT)||(custom&&jsHasT)
 const animated=adjustable('time')&&evolves&&w.animate!==false
 const duration=polar?max(.01,end-start):r==='steps'?max(1,w.steps.length-1):custom?max(.01,w.to??10):1
 if(animated)field('time',polar?'θ (rad)':custom?'t (s)':r==='steps'?'步骤':'进度',0,duration,polar?duration*.36:custom?0:duration,r==='steps'?1:duration/1000)
 else p.time=clamp(p.time??(custom?0:duration),0,duration)
 p.speed=clamp(p.speed??w.speed??1,.25,3)
 if(!panel.children.length)panel.hidden=true

 const dragLimits=integral&&(adjustable('a')||adjustable('b'))
 const interactive=!still&&(dragLimits||surface||washer||r==='geometry'||(custom&&/\bpoint\b/.test(jsStripped)))
 const showBar=!still&&(animated||interactive||panel.children.length>0)
 const bar=showBar?el('div',box,null,'bar'):null
 let frame,worker,timer,pending=false,drag=null,stopped=false,retryBtn=null
 const play=animated&&bar?button(bar,'播放',()=>frame?stop():run()):null
 if(animated&&bar){
  const speeds=[1,1.5,2,0.5]
  const spd=button(bar,p.speed+'x',()=>{
   const next=speeds[(speeds.findIndex(x=>Math.abs(x-p.speed)<.05)+1)%speeds.length]
   p.speed=next;spd.textContent=next+'x';save()
  })
 }
 function stop(){const active=!!frame;cancelAnimationFrame(frame);frame=0;if(play)play.textContent='播放';if(active)save()}
 function run(){
  if(frame||stopped||!animated)return
  if(p.time>=duration)p.time=0
  if(play)play.textContent='暂停'
  let last=performance.now(),checkpoint=last
  function loop(now){
   if(!box.isConnected||document.hidden){stop();return}
   if(now-last>32){
    p.time=min(duration,p.time+min(100,now-last)*p.speed*(custom?1:duration/7)/1000)
    fields.time?.();last=now;draw()
    if(now-checkpoint>800){save();checkpoint=now}
   }
   if(p.time>=duration||stopped)stop();else frame=requestAnimationFrame(loop)
  }frame=requestAnimationFrame(loop)
 }
 function reset(){
  stop();for(const k in p)delete p[k]
  Object.assign(p,defaults);p.speed=w.speed??1;p.time=animated||custom?0:duration
  if(r==='pid')Object.assign(p,{mass:w.mass??1,damping:w.damping??1,stiffness:w.stiffness??1})
  Object.values(fields).forEach(f=>f());save();draw()
 }
 if(bar&&(animated||controls.length||interactive||r==='matrix'||r==='pid'))button(bar,'重置',reset)
 if(bar&&!bar.children.length)bar.remove()
 if(bar&&(surface||washer))el('small',bar,'拖动旋转视角')
 if(bar&&r==='geometry')el('small',bar,'拖动控制点')
 if(bar&&dragLimits)el('small',bar,'拖动横轴端点')
 function kill(){o.hidden=false;stopped=true;stop();clearTimeout(timer);worker?.terminate();worker=null;pending=false}
 box.dispose=kill
 function showRetry(){
  if(retryBtn)return
  retryBtn=button(bar||box,'重新加载',()=>{retryBtn.remove();retryBtn=null;kill();stopped=false;draw()})
 }
 function sandbox(){
  if(pending||stopped)return
  if(!worker){
   const u=URL.createObjectURL(new Blob([WORKER_CODE],{type:'text/javascript'}))
   worker=new Worker(u);URL.revokeObjectURL(u)
   worker.onerror=()=>{kill();o.textContent='隔离环境启动失败';showRetry()}
   worker.onmessage=({data})=>{
    clearTimeout(timer);pending=false
    if(!data||data.error||!Array.isArray(data.ops)){
     kill()
     o.textContent='程序已停止 · '+(data?.error||'超出预算或语法错误')
     showRetry()
     return
    }
    clear();delete cv.dataset.pending
    for(const op of data.ops){
     if(!Array.isArray(op)||typeof op[0]!=='string')continue
     const name=op[0]
     if(name==='line'&&op.slice(1,5).every(Number.isFinite)){
      line(op[1],op[2],op[3],op[4],safeColor(op[5],primary),clamp(Number.isFinite(op[6])?op[6]:2,0.5,12))
     }else if(name==='circle'&&op.slice(1,4).every(Number.isFinite)){
      dot(op[1],op[2],safeColor(op[4],red),clamp(op[3],0,600))
     }else if(name==='ellipse'&&op.slice(1,5).every(Number.isFinite)){
      const rot=Number.isFinite(op[5])?op[5]:0
      ctx.beginPath();ctx.ellipse(op[1],op[2],clamp(abs(op[3]),0,600),clamp(abs(op[4]),0,600),rot,0,tau)
      if(op[7]){ctx.fillStyle=safeColor(op[7],'rgba(37,99,235,0.12)');ctx.fill()}
      if(op[6]!=='none'){ctx.strokeStyle=safeColor(op[6],primary);ctx.lineWidth=2;ctx.stroke()}
     }else if(name==='poly'&&Array.isArray(op[1])&&op[1].length>=2){
      const pts=op[1].filter(q=>Array.isArray(q)&&q.length>=2&&Number.isFinite(q[0])&&Number.isFinite(q[1]))
      if(pts.length>=2){
       ctx.beginPath();ctx.moveTo(pts[0][0],pts[0][1])
       for(let i=1;i<pts.length;i++)ctx.lineTo(pts[i][0],pts[i][1])
       if(op[3]){ctx.closePath();ctx.fillStyle=safeColor(op[3],'rgba(37,99,235,0.12)');ctx.fill()}
       if(op[2]!=='none'){ctx.strokeStyle=safeColor(op[2],primary);ctx.lineWidth=2;ctx.stroke()}
      }
     }else if(name==='rect'&&op.slice(1,5).every(Number.isFinite)){
      if(op[6]){ctx.fillStyle=safeColor(op[6],'rgba(37,99,235,0.12)');ctx.fillRect(op[1],op[2],op[3],op[4])}
      if(op[5]!=='none'){ctx.strokeStyle=safeColor(op[5],primary);ctx.lineWidth=1.8;ctx.strokeRect(op[1],op[2],op[3],op[4])}
     }else if(name==='text'&&Number.isFinite(op[1])&&Number.isFinite(op[2])&&typeof op[3]==='string'){
      label(op[3].slice(0,100),op[1],op[2],safeColor(op[4],'#334155'))
     }
    }
    const summary=controls.map(c=>(c.label||c.id)+' = '+fmt(p[c.id])).join('   ')
    const base=animated?('t = '+fmt(p.time)+' s'+(summary?'   '+summary:'')):(summary||'')
    o.hidden=!base&&!data.truncated
    o.textContent=base+(data.truncated?' · 已精简显示':'')
   }
  }
  pending=true;cv.dataset.pending='true';timer=setTimeout(()=>{kill();o.textContent='已超时停止';showRetry()},1800)
  worker.postMessage({body:w.js,args:[p,p.time,[p.px??300,p.py??170]]})
 }
 function clear(){ctx.fillStyle='#ffffff';ctx.fillRect(0,0,600,340)}
 function line(x,y,u,v,c=grid,d=1){ctx.beginPath();ctx.strokeStyle=c;ctx.lineWidth=d;ctx.moveTo(x,y);ctx.lineTo(u,v);ctx.stroke()}
 function dot(x,y,c=red,r=5.5){ctx.beginPath();ctx.fillStyle=c;ctx.arc(x,y,r,0,tau);ctx.fill()}
 function label(t,x,y,c='#334155'){ctx.fillStyle=c;ctx.fillText(t,x,y,575)}
 const functionAxis=r==='function'&&end>start
 const matrixExtent=r==='matrix'&&!w.scale?max(1.5,abs(p.a+p.b)*.62,abs(p.a)*.62,abs(p.b)*.62,abs(p.c+p.d)*1.15,abs(p.c)*1.15,abs(p.d)*1.15):scale
 const unit=150/matrixExtent,X=x=>functionAxis?30+540*(x-start)/(end-start):300+x*unit,Y=y=>170-y*unit
 const seg=(a,b,c=primary,d=2)=>line(X(a[0]),Y(a[1]),X(b[0]),Y(b[1]),c,d)
 function curve(f,a,b,c=primary,d=2.8,n=400){
  let z
  for(let i=0;i<=n;i++){
   const v=f(a+(b-a)*i/n)
   if(z&&v.every(Number.isFinite)&&z.every(Number.isFinite)&&abs(z[1]-v[1])<scale*1.6)seg(z,v,c,d)
   z=v
  }
 }
 function grid2(){
  if(functionAxis){
   for(let i=0;i<=8;i++){
    line(30+i*67.5,12,30+i*67.5,322);line(30,20+i*37.5,570,20+i*37.5)
   }
   line(30,170,570,170,'#94a3b8',1.5)
   if(start<=0&&end>=0)line(X(0),12,X(0),322,'#94a3b8',1.5)
   label(fmt(start),24,193);label(fmt(end),514,193);label(fmt(scale),4,18);label('x',580,170)
   return
  }
  for(let i=-8;i<=8;i++){
   if(polar){
    if(i>0){ctx.strokeStyle=grid;ctx.lineWidth=1;ctx.beginPath();ctx.arc(300,170,i*37.5,0,tau);ctx.stroke()}
    const a=i*PI/8;line(300,170,300+360*cos(a),170-360*sin(a))
   }else{line(300+i*37.5,0,300+i*37.5,340);line(0,170+i*37.5,600,170+i*37.5)}
  }
  line(0,170,600,170,'#94a3b8',1.5);line(300,0,300,340,'#94a3b8',1.5)
  label('0',284,190);label(fmt(matrixExtent),450,190);label('y',308,19);label('x',582,191)
 }
 function draw(){
  try{
   if(custom)return sandbox()
   clear()
   const z=p.time/duration,t=start+(end-start)*z,f=x=>F({...p,x,t}),g=x=>G({...p,x,t})
   if(![surface,washer,r==='pid',r==='steps',r==='chart'].some(Boolean))grid2()
   if(w.aux)curve(x=>[x,H({...p,x,t})],functionAxis?start:-scale*2,functionAxis?end:scale*2,red,2)
   if(polar||r==='parametric'){
    const factor=polar&&!controls.length?p.radiusFactor??1:1
    const point=a=>{const v={...p,theta:a,t:a},rad=F(v)*factor;return polar?[rad*cos(a),rad*sin(a)]:[G(v),rad]}
    curve(point,start,end,'#cbd5e1',2);curve(point,start,t,primary,3.5)
    const [x,y]=point(t)
    if(polar)seg([0,0],[scale*cos(t),scale*sin(t)],blue,1.8)
    seg([0,0],[x,y],red,2.8);seg([x,0],[x,y],blue,1);seg([0,y],[x,y],blue,1)
    dot(X(x),Y(y));o.textContent=(polar?'θ = '+fmt(t)+'   r = '+fmt(factor*F({...p,theta:t,t})):'t = '+fmt(t))+'   (x, y) = ('+fmt(x)+', '+fmt(y)+')'
   }else if(integral){
    const n=Math.round(p.n),dx=(p.b-p.a)/n
    let sum=0,exact=0
    ctx.fillStyle='rgba(37,99,235,0.16)';ctx.strokeStyle=primary;ctx.lineWidth=1
    for(let i=0;i<n;i++){const x=p.a+i*dx,h=f(x);sum+=dx*h;ctx.fillRect(X(x),170,dx*unit,-h*unit);ctx.strokeRect(X(x),170,dx*unit,-h*unit)}
    for(let i=0;i<=1024;i++)exact+=f(p.a+i*(p.b-p.a)/1024)*(i===0||i===1024?1:i%2?4:2)
    exact*=(p.b-p.a)/3072
    curve(x=>[x,f(x)],-scale*2,scale*2,primary)
    dot(X(p.a),170);dot(X(p.b),170)
    o.textContent='左和 '+fmt(sum)+'   积分 ≈ '+fmt(exact)+'   误差 '+fmt(abs(sum-exact))
   }else if(r==='function'){
    curve(x=>[x,f(x)],start,end,primary,2.6,1200)
    if(animated){dot(X(t),Y(f(t)));o.textContent='x = '+fmt(t)+'   f(x) = '+fmt(f(t))}
    else o.textContent='y = '+w.expression+'   ['+fmt(start)+', '+fmt(end)+']'
   }else if(r==='geometry'){
    const pts=w.points.map(([x,y],i)=>[p['x'+i]??x,p['y'+i]??y])
    pts.forEach((q,i)=>{seg(q,pts[(i+1)%pts.length]);dot(X(q[0]),Y(q[1]))})
    o.textContent=(still?'顶点  ':'拖动点  ')+pts.map(a=>a.map(fmt).join(', ')).join('  ·  ')
   }else if(r==='matrix'){
    const a=1+z*(p.a-1),b=z*p.b,c=z*p.c,d=1+z*(p.d-1),M=(x,y)=>[a*x+b*y,c*x+d*y]
    for(let i=-10;i<=10;i++){seg(M(i,-10),M(i,10),'#c3d9fa',1);seg(M(-10,i),M(10,i),'#c3d9fa',1)}
    const quad=(points,stroke,fill,dash=[])=>{
     ctx.save();ctx.beginPath();ctx.setLineDash(dash)
     for(const [i,[x,y]] of points.entries())ctx[i?'lineTo':'moveTo'](X(x),Y(y))
     ctx.closePath();ctx.fillStyle=fill;ctx.fill();ctx.lineWidth=2;ctx.strokeStyle=stroke;ctx.stroke();ctx.restore()
    }
    quad([[0,0],[1,0],[1,1],[0,1]],'#64748b','#64748b10',[5,4])
    quad([M(0,0),M(1,0),M(1,1),M(0,1)],primary,'#2563eb2b')
    for(const [q,col] of [[M(1,0),red],[M(0,1),primary]]){seg([0,0],q,col,3.6);dot(X(q[0]),Y(q[1]),col)}
    o.textContent='det = '+fmt(a*d-b*c)+'   面积 × '+fmt(abs(a*d-b*c))
   }else if(surface||washer){
    const h=p.yaw??.6,v=p.pitch??.48,ch=cos(h),sh=sin(h),cvv=cos(v),sv=sin(v)
    function proj(x,y,z){const a=x*ch-y*sh,b=x*sh+y*ch;return [a+(washer?scale*.38:0),z*cvv-b*sv]}
    if(washer){
     const pt=(x,a,R)=>proj(x-(start+end)/2,R*cos(a),R*sin(a))
     for(let i=0;i<=24;i++){const x=start+(end-start)*i/24;for(const R of [f,g])curve(a=>pt(x,a,R(x)),0,tau*z,R===f?'#60a5fa':'#a5b4fc',1,60)}
     for(let j=0;j<16;j++)curve(x=>pt(x,tau*z*j/15,f(x)),start,end,primary,1,40)
     // Translucent highlighted washer slice at current x = t
     const outR=f(t),inR=g(t)
     if(Number.isFinite(outR)&&Number.isFinite(inR)){
      ctx.beginPath()
      for(let i=0;i<=60;i++){const a=tau*i/60,q=pt(t,a,outR);if(i===0)ctx.moveTo(X(q[0]),Y(q[1]));else ctx.lineTo(X(q[0]),Y(q[1]))}
      ctx.closePath()
      for(let i=60;i>=0;i--){const a=tau*i/60,q=pt(t,a,inR);if(i===60)ctx.moveTo(X(q[0]),Y(q[1]));else ctx.lineTo(X(q[0]),Y(q[1]))}
      ctx.closePath()
      ctx.fillStyle='rgba(234,88,12,0.18)';ctx.fill('evenodd')
     }
     for(const R of [f,g])curve(a=>pt(t,a,R(t)),0,tau,R===f?red:primary,2.8,80)
     for(let i=0;i<100;i++){const x=start+(end-start)*i/100;line(12+i*1.5,245-f(x)*unit,12+i*1.5,245-g(x)*unit,'#93c5fd',2)}
     line(10,245,164,245,primary);line(12+150*z,245-f(t)*unit,12+150*z,245-g(t)*unit,red,4)
     label('x = '+fmt(t),14,272);o.textContent='R = '+fmt(outR)+'   r = '+fmt(inR)+'   V = π ∫['+start+', '+end+'] (('+w.expression+')² − ('+(w.inner||0)+')²) dx'
    }else{
     // Sample 3D surface first so we can auto-fit tall surfaces (like z = x*y or x^2+y^2) cleanly inside the canvas
     const N=22,raw=[],vals=[]
     for(let i=0;i<=N;i++){
      const row=[],x=start+(end-start)*i/N
      for(let j=0;j<=N;j++){
       const y=start+(end-start)*j/N,zv=F({...p,x,y,t})
       const valid=Number.isFinite(zv)&&abs(zv)<max(scale*12,1e4)
       if(valid)vals.push(zv)
       row.push(valid?{x,y,z:zv}:null)
      }
      raw.push(row)
     }
     const zMin=vals.length?min(...vals):-1,zMax=vals.length?max(...vals):1,zSpan=max(1e-6,zMax-zMin),zMid=(zMin+zMax)/2
     const spanXY=max(1e-6,end-start),midXY=(start+end)/2
     const targetHalfZ=spanXY*0.36,zScale=max(abs(zMax-zMid),abs(zMin-zMid))>targetHalfZ?targetHalfZ/max(abs(zMax-zMid),abs(zMin-zMid)):1
     const fitUnit=min(unit*0.72,118/max(spanXY*0.55,1))
     const projS=(x,y,zn)=>{
      const nx=x-midXY,ny=y-midXY,a=nx*ch-ny*sh,b=nx*sh+ny*ch
      return [300+a*fitUnit,172-(zn*cvv-b*sv)*fitUnit,b*cvv+zn*sv]
     }
     // Subtle 3D reference axes
     const ax=spanXY*0.54,az=targetHalfZ*1.12
     for(const [u,v3,tag] of [[[midXY-ax,midXY,0],[midXY+ax,midXY,0],'x'],[[midXY,midXY-ax,0],[midXY,midXY+ax,0],'y'],[[midXY,midXY,-az],[midXY,midXY,az],'z']]){
      const p0=projS(...u),p1=projS(...v3)
      line(p0[0],p0[1],p1[0],p1[1],'#cbd5e1',1.2)
      label(tag,p1[0]+4,p1[1]+4,'#64748b')
     }
     // Painter's algorithm (farthest to nearest): depth-sorted translucent height-shaded quads
     const pts=raw.map(row=>row.map(pt=>pt?{z:pt.z,p:projS(pt.x,pt.y,(pt.z-zMid)*zScale)}:null))
     const quads=[]
     for(let i=0;i<N;i++)for(let j=0;j<N;j++){
      const a=pts[i][j],b=pts[i+1][j],c=pts[i+1][j+1],d=pts[i][j+1]
      if(!a||!b||!c||!d)continue
      const depth=(a.p[2]+b.p[2]+c.p[2]+d.p[2])/4
      const u=clamp(((a.z+b.z+c.z+d.z)/4-zMin)/zSpan,0,1)
      quads.push({a:a.p,b:b.p,c:c.p,d:d.p,depth,u})
     }
     quads.sort((p1,p2)=>p1.depth-p2.depth)
     const shade=u=>{
      const r0=u<.5?59+(20-59)*(u*2):20+(249-20)*((u-.5)*2)
      const g0=u<.5?130+(184-130)*(u*2):184+(115-184)*((u-.5)*2)
      const b0=u<.5?246+(166-246)*(u*2):166+(22-166)*((u-.5)*2)
      return `rgba(${r0|0},${g0|0},${b0|0},0.82)`
     }
     ctx.strokeStyle='rgba(15,23,42,0.18)';ctx.lineWidth=0.75
     for(const q of quads){
      ctx.beginPath();ctx.moveTo(q.a[0],q.a[1]);ctx.lineTo(q.b[0],q.b[1]);ctx.lineTo(q.c[0],q.c[1]);ctx.lineTo(q.d[0],q.d[1]);ctx.closePath()
      ctx.fillStyle=shade(q.u);ctx.fill();ctx.stroke()
     }
     o.textContent='z = '+w.expression+(vals.length?'   ['+fmt(zMin)+', '+fmt(zMax)+']':'')
    }
   }else if(r==='steps'){
    const i=Math.round(z*(w.steps.length-1));label('STEP '+(i+1),24,55,primary)
    for(let j=0;j<9;j++)label(w.steps[i].slice(28*j,28*j+28),24,98+j*25)
    o.textContent=w.steps[i]
   }else{
    const sim=r==='pid'?response(p):null,a=sim?sim.y:w.data,hi=max(...a,1)*1.08,lo=min(...a,0),y=v=>310-280*(v-lo)/(hi-lo)
    for(let i=0;i<=5;i++){line(46,30+i*56,590,30+i*56);label(fmt(hi-(hi-lo)*i/5).slice(0,5),1,35+i*56)}
    if(sim){line(46,y(1),590,y(1),red,2);label('0 s',46,333);label('20 s',546,333)}
    for(let i=1;i<a.length;i++)line(46+540*(i-1)/(a.length-1),y(a[i-1]),46+540*i/(a.length-1),y(a[i]),primary,2.8)
    o.textContent=sim?'相对目标超调 '+fmt(max(0,sim.peak-1)*100)+'% · 调节 '+(sim.last>=3999?'未稳定':fmt((sim.last+1)*.005)+' s')+' · 20 s 误差 '+fmt(sim.error):'均值 '+fmt(a.reduce((s,x)=>s+x,0)/a.length)
   }
  }catch(e){o.textContent=e.message}
 }
 if(interactive)cv.classList.add('interactive')
 cv.onpointerdown=e=>{
  if(!interactive||!e.isPrimary)return
  const x=(e.offsetX/cv.clientWidth*600-300)/unit,y=(170-e.offsetY/cv.clientHeight*340)/unit
  drag={x,y,yaw:p.yaw??.6,pitch:p.pitch??.48,idPointer:e.pointerId,sx:e.clientX,sy:e.clientY,
   pending:e.pointerType==='touch'&&!cv.closest('.expanded')&&!document.body.classList.contains('export')}
  if(dragLimits)drag.id=(!adjustable('b')||adjustable('a')&&abs(p.a-x)<abs(p.b-x))?'a':'b'
  if(r==='geometry')drag.i=w.points.map(([a,b],i)=>[Math.hypot((p['x'+i]??a)-x,(p['y'+i]??b)-y),i]).sort((a,b)=>a[0]-b[0])[0][1]
  if(!drag.pending){cv.setPointerCapture(e.pointerId);cv.onpointermove(e)}
 }
 cv.onpointermove=e=>{
  if(!drag||e.pointerId!==drag.idPointer)return
  if(drag.pending){
   const dx=Math.abs(e.clientX-drag.sx),dy=Math.abs(e.clientY-drag.sy)
   if(Math.max(dx,dy)<7)return
   if(dy>=dx){drag=null;return}
   drag.pending=false;cv.setPointerCapture(e.pointerId)
  }
  const u=e.offsetX/cv.clientWidth*600,v=e.offsetY/cv.clientHeight*340,x=(u-300)/unit,y=(170-v)/unit
  if(integral){p[drag.id]=clamp(x,-scale,scale);fields[drag.id]()}
  if(surface||washer){p.yaw=drag.yaw+(x-drag.x)/scale;p.pitch=drag.pitch+(y-drag.y)/scale}
  if(r==='geometry'){p['x'+drag.i]=x;p['y'+drag.i]=y}
  if(custom){p.px=u;p.py=v}
  draw()
 }
 cv.onpointercancel=()=>{drag=null}
 cv.onpointerup=e=>{
  if(!drag||drag.idPointer!==e.pointerId)return
  if(drag.pending){drag.pending=false;cv.onpointermove(e)}
  drag=null;save()
 }
 Object.values(fields).forEach(f=>f());draw()
 return cv
}
function mindmap(box,w,save){
 const state=w.state,stage=el('div',box,null,'stage'),cv=el('canvas',stage,null,'map')
 const still=w.presentation==='still'
 const label=el('label',still?null:box,'分支'),slider=el('input',label),caption=el('span',label)
 slider.type='range';slider.min=0;slider.max=w.branches.length;slider.value=state.focus
 const tools=el('div',still?null:box,null,'bar')
 const pan=button(tools,'拖动导图',()=>{pan.textContent=cv.classList.toggle('moving')?'恢复滚动':'拖动导图'})
 button(tools,'复位',()=>{slider.value=0;slider.oninput()})
 const tree=document.createElement('canvas'),ctx=tree.getContext('2d')
 function layout(){
  const focus=state.focus,groups=focus?[w.branches[focus-1]]:w.branches
  caption.textContent=focus+' / '+w.branches.length+(focus?'':' · 全部')
  ctx.font='16px system-ui'
  function node(text,x,width){
   const lines=['']
   for(const c of text.replace(/\s+/g,' ')){
    if(ctx.measureText(lines.at(-1)+c).width>width-24)lines.push('')
    lines[lines.length-1]+=c
   }
   return {x,width,lines,h:lines.length*23+18}
  }
  const root=node(w.root,14,164)
  let y=14
  const arms=groups.map(({title,items},i)=>{
   const start=y,branch=node(title,209,180),leaves=items.map(t=>node(t,422,348))
   const height=max(branch.h,leaves.reduce((a,b)=>a+b.h+7,-7))
   branch.y=y+height/2
   let top=branch.y-leaves.reduce((a,b)=>a+b.h+7,-7)/2
   for(const leaf of leaves){leaf.y=top+leaf.h/2;top+=leaf.h+7}
   y=start+height+18
   return {branch,leaves,color:[primary,'#7c3aed',red,'#0d9488'][(focus?focus-1:i)%4]}
  })
  const height=max(root.h+30,y),scale=min(2,8000/height)
  root.y=height/2
  tree.width=784*scale;tree.height=height*scale
  ctx.scale(scale,scale);ctx.fillStyle='#ffffff';ctx.fillRect(0,0,785,height+1)
  ctx.font='16px system-ui';ctx.textBaseline='middle'
  function draw(n,color,solid){
   const {x,width,y,h,lines}=n
   ctx.fillStyle=solid?color:color+'14'
   ctx.beginPath()
   if(ctx.roundRect)ctx.roundRect(x,y-h/2,width,h,11)
   else ctx.rect(x,y-h/2,width,h)
   ctx.fill();ctx.fillStyle=solid?'white':'#18181b'
   lines.forEach((t,i)=>ctx.fillText(t,x+12,y+(i-(lines.length-1)/2)*23,width-20))
  }
  function link(a,b,color){
   const x=a.x+a.width,mid=(x+b.x)/2
   ctx.strokeStyle=color+'88';ctx.lineWidth=2
   ctx.beginPath();ctx.moveTo(x,a.y);ctx.bezierCurveTo(mid,a.y,mid,b.y,b.x,b.y);ctx.stroke()
  }
  for(const {branch,leaves,color} of arms){
   link(root,branch,color);draw(branch,color,true)
   for(const n of leaves){link(branch,n,color);draw(n,color,false)}
  }
  draw(root,'#18181b',true)
  paint()
 }
 function paint(){
  if(still){cv.width=tree.width;cv.height=tree.height;cv.getContext('2d').drawImage(tree,0,0);return}
  const width=stage.clientWidth||360,zoom=min(1.2,max(.72,width/784))
  const W=784*zoom,H=W*tree.height/tree.width,h=clamp(H,184,480)
  const ratio=min(2,devicePixelRatio||1)
  cv.width=width*ratio;cv.height=h*ratio;cv.style.height=h+'px'
  state.panX=clamp(state.panX,min(0,width-W),0);state.panY=clamp(state.panY,min(0,h-H),0)
  const g=cv.getContext('2d');g.scale(ratio,ratio)
  g.fillStyle='#ffffff';g.fillRect(0,0,width,h)
  g.drawImage(tree,max(0,(width-W)/2)+state.panX,max(0,(h-H)/2)+state.panY,W,H)
 }
 slider.oninput=()=>{Object.assign(state,{focus:+slider.value,panX:0,panY:0});layout();save()}
 let drag
 cv.onpointerdown=e=>{
  if(still||!e.isPrimary||e.pointerType==='touch'&&!cv.classList.contains('moving')&&!cv.closest('.expanded')&&!document.body.classList.contains('export'))return
  drag={id:e.pointerId,x:e.clientX,y:e.clientY,px:state.panX,py:state.panY};cv.setPointerCapture(e.pointerId)
 }
 cv.onpointermove=e=>{if(drag&&e.pointerId===drag.id){state.panX=drag.px+e.clientX-drag.x;state.panY=drag.py+e.clientY-drag.y;paint()}}
 cv.onpointercancel=cv.onpointerup=e=>{if(drag&&e.pointerId===drag.id){drag=null;save()}}
 layout()
 return cv
}
