import {parse,response} from './protocol.js'
import clean from 'dompurify'
export function el(tag,parent,text,cls){
 const a=document.createElement(tag);if(text!=null)a.textContent=text
 if(cls)a.className=cls;parent?.append(a);return a
}
export function button(parent,label,action){const b=el('button',parent,label);b.onclick=action;return b}
const green='#137e69',blue='#4267c6',red='#dc6947',grid='#dee9e6'
const {PI,cos,sin,sqrt,min,max,abs}=Math, tau=2*PI
const fmt=x=>Number.isFinite(x)?String(+x.toFixed(4)):'无定义'
const clamp=(x,a,b)=>max(a,min(b,x))
export function plot(box,w,save=()=>{}){
 const r=w.renderer,p=w.state,defaults={},fields={},vars=['x','y','theta','t',...w.controls.map(c=>c.id)]
 const compile=s=>s?parse(s,vars):()=>0
 const F=compile(['polar','parametric','function','surface','washer','integral'].includes(r)?w.expression:null),G=compile(w.xExpr||w.inner),H=compile(w.aux)
 const polar=r==='polar',integral=r==='integral',washer=r==='washer',custom=r==='custom',surface=r==='surface'
 const start=w.from??(integral||polar||washer||r==='parametric'?0:-4),end=w.to??(integral||washer?2:polar||r==='parametric'?tau:4)
 const scale=clamp(w.scale??(polar?2.5:4),.001,1e4)
 const stage=el('div',box,null,'stage')
 if(custom){
  const root=el('div',stage).attachShadow({mode:'open'})
  const style=el('style',root)
  style.textContent=(w.css||'').split('}').map(s=>/^ *[a-z.][a-z0-9 -]*\{[a-z0-9:#% ;.-]+\s*$/i.test(s)&&!/position|transform|animation|url|filter|shadow|transition|behavior/i.test(s)?s+'}':'').join('')
  el('div',root).innerHTML=clean.sanitize(w.html||'',{ALLOWED_TAGS:['p','span','strong','b','div','small','em','br','sub','sup'],ALLOWED_ATTR:['class']})
 }
 const cv=el('canvas',stage),o=el('output',stage),ctx=cv.getContext('2d')
 cv.width=1200;cv.height=680;ctx.scale(2,2);ctx.lineCap='round';ctx.font='17px sans-serif'
 const panel=el('div',box,null,'controls')
 function field(id,label,low,high,value,step=.01,number=false){
  const row=el('label',panel,label),input=el('input',row),v=el('span',row)
  input.type=number?'number':'range';input.min=low;input.max=high;input.step=step
  defaults[id]=value;p[id]=clamp(p[id]??value,low,high)
  input.oninput=()=>{if(input.value!==''){p[id]=clamp(+input.value,low,high);v.textContent=number?'':fmt(p[id]);draw();save()}}
  fields[id]=()=>{input.value=p[id];v.textContent=number?'':fmt(p[id])}
 }
 const used=[w.expression,w.xExpr,w.aux,w.inner].join(' ').match(/[a-zA-Z]\w*/g)||[]
 const controls=w.controls.filter(c=>custom||used.includes(c.id))
 for(const c of controls)field(c.id,c.id,c.min,c.max,c.value,c.step??.01,c.type==='number')
 if(polar&&!controls.length)field('radiusFactor','极径倍率',.1,3,1,.05)
 if(integral){field('a','下限',-scale,scale,start);field('b','上限',-scale,scale,end);field('n','矩形数',1,300,w.n??12,1)}
 if(r==='matrix')Array.from('abcd').forEach((k,i)=>field(k,k,-10,10,(w.matrix||[1,1,0,1])[i],.1,true))
 if(r==='pid'){
  Object.assign(p,{mass:w.mass??1,damping:w.damping??1,stiffness:w.stiffness??1})
  for(const [id,l,d] of [['kp','Kp',3],['ki','Ki',1],['kd','Kd',.5]])field(id,l,0,30,w[id]??d,.05)
  el('small',panel,p.mass+'y″ + '+p.damping+'y′ + '+p.stiffness+'y = u · 单位阶跃负反馈，微分作用于测量，零初值，步长 5 ms，±2% 调节带')
 }
 const animated=!['integral','geometry','pid','chart'].includes(r)
 const duration=polar?max(.01,end-start):r==='steps'?max(1,w.steps.length-1):custom?max(.01,w.to??10):1
 if(animated)field('time',polar?'θ (rad)':custom?'t (s)':'进度',0,duration,polar?duration*.36:custom?0:duration,duration/1000)
 field('speed','倍速',.1,3,w.speed??1,.1)
 if(!animated)fields.speed&&panel.lastChild.remove()
 const bar=el('div',box,null,'bar')
 let frame,worker,timer,pending=false,drag=null,stopped=false
 const play=animated&&button(bar,'播放',()=>frame?stop():run())
 function stop(){cancelAnimationFrame(frame);frame=0;if(play)play.textContent='播放';save()}
 function run(){
  if(frame||stopped)return
  if(p.time>=duration)p.time=0
  play.textContent='暂停';let last=performance.now(),checkpoint=last
  function loop(now){
   if(!box.isConnected||document.hidden){stop();return}
   if(now-last>32){
    p.time=min(duration,p.time+min(100,now-last)*p.speed*(custom?1:duration/7)/1000)
    fields.time();last=now;draw()
    if(now-checkpoint>800){save();checkpoint=now}
   }
   if(p.time>=duration||stopped)stop();else frame=requestAnimationFrame(loop)
  }frame=requestAnimationFrame(loop)
 }
 function reset(){
  stop();for(const k in p)delete p[k]
  Object.assign(p,defaults);if(animated)p.time=0
  Object.values(fields).forEach(f=>f());save();draw()
 }
 button(bar,'重置',reset)
 if(surface||washer)el('small',bar,'左右拖动旋转，展开后可自由旋转')
 if(r==='geometry')el('small',bar,'展开后可自由拖动控制点')
 if(integral)el('small',bar,'拖动横轴上的端点')
 function kill(){stopped=true;stop();clearTimeout(timer);worker?.terminate();worker=null;pending=false}
 box.dispose=kill
 function sandbox(){
  if(pending||stopped)return
  if(!worker){
   const u=URL.createObjectURL(new Blob([WORKER_CODE],{type:'text/javascript'}))
   worker=new Worker(u);URL.revokeObjectURL(u)
   worker.onerror=()=>{kill();o.textContent='隔离环境启动失败'}
   worker.onmessage=({data})=>{
    clearTimeout(timer);pending=false
    if(!Array.isArray(data)){kill();o.textContent='程序已停止 · 超出预算或语法错误';return}
    clear()
    for(const op of data.slice(0,1300)){
     if(!Array.isArray(op)||!op.slice(1,3).every(Number.isFinite))continue
     const [name,x,y,a,b,c]=op,color=x=>/^#[0-9a-f]{6}$/i.test(x)?x:green
     if(name==='line'&&Number.isFinite(a)&&Number.isFinite(b))line(x,y,a,b,color(c),2)
     if(name==='circle'&&Number.isFinite(a))dot(x,y,color(b),clamp(a,0,600))
     if(name==='text'&&typeof a==='string')label(a.slice(0,100),x,y)
    }
    o.textContent='t = '+fmt(p.time)+' s'
   }
  }
  pending=true;timer=setTimeout(()=>{kill();o.textContent='已超时停止'},1800)
  worker.postMessage({body:w.js,args:[p,p.time,[p.px??300,p.py??170]]})
 }
 if(custom){
  button(bar,'强制停止',()=>{kill();o.textContent='已停止'})
  button(bar,'重新加载',()=>{kill();stopped=false;draw()})
 }
 function clear(){ctx.fillStyle='#fcfefc';ctx.fillRect(0,0,600,340)}
 function line(x,y,u,v,c=grid,d=1){ctx.beginPath();ctx.strokeStyle=c;ctx.lineWidth=d;ctx.moveTo(x,y);ctx.lineTo(u,v);ctx.stroke()}
 function dot(x,y,c=red,r=6){ctx.beginPath();ctx.fillStyle=c;ctx.arc(x,y,r,0,tau);ctx.fill()}
 function label(t,x,y,c='#314c49'){ctx.fillStyle=c;ctx.fillText(t,x,y,575)}
 const functionAxis=r==='function'&&end>start
 const unit=150/scale,X=x=>functionAxis?30+540*(x-start)/(end-start):300+x*unit,Y=y=>170-y*unit
 const seg=(a,b,c=green,d=2)=>line(X(a[0]),Y(a[1]),X(b[0]),Y(b[1]),c,d)
 function curve(f,a,b,c=green,d=3,n=400){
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
   line(30,170,570,170,'#91aaa5',1.5)
   if(start<=0&&end>=0)line(X(0),12,X(0),322,'#91aaa5',1.5)
   label(fmt(start),24,193);label(fmt(end),514,193);label(fmt(scale),4,18);label('x',580,170)
   return
  }
  for(let i=-8;i<=8;i++){
   if(polar){
    if(i>0){ctx.strokeStyle=grid;ctx.lineWidth=1;ctx.beginPath();ctx.arc(300,170,i*37.5,0,tau);ctx.stroke()}
    const a=i*PI/8;line(300,170,300+360*cos(a),170-360*sin(a))
   }else{line(300+i*37.5,0,300+i*37.5,340);line(0,170+i*37.5,600,170+i*37.5)}
  }
  line(0,170,600,170,'#91aaa5',1.5);line(300,0,300,340,'#91aaa5',1.5)
  label('0',284,190);label(fmt(scale),450,190);label('y',308,19);label('x',582,191)
 }
 function draw(){
  try{
   if(custom)return sandbox()
   clear()
   const z=p.time/duration,t=start+(end-start)*z,f=x=>F({...p,x,t}),g=x=>G({...p,x,t})
   if(![surface,washer,r==='pid',r==='steps',r==='chart'].some(Boolean))grid2()
   if(w.aux)curve(x=>[x,H({...p,x,t})],functionAxis?start:-scale*2,functionAxis?end:scale*2,red,2)
   if(polar||r==='parametric'){
    const factor=polar&&!controls.length?p.radiusFactor:1
    const point=a=>{const v={...p,theta:a,t:a},rad=F(v)*factor;return polar?[rad*cos(a),rad*sin(a)]:[G(v),rad]}
    curve(point,start,end,'#c6dad6',2);curve(point,start,t,green,4)
    const [x,y]=point(t)
    if(polar)seg([0,0],[scale*cos(t),scale*sin(t)],blue,2)
    seg([0,0],[x,y],red,3);seg([x,0],[x,y],blue,1);seg([0,y],[x,y],blue,1)
    dot(X(x),Y(y));o.textContent=(polar?'θ = '+fmt(t)+'   r = '+fmt(factor*F({...p,theta:t,t})):'t = '+fmt(t))+'   (x, y) = ('+fmt(x)+', '+fmt(y)+')'
   }else if(integral){
    const n=Math.round(p.n),dx=(p.b-p.a)/n
    let sum=0,exact=0
    ctx.fillStyle='#298b7733';ctx.strokeStyle=green;ctx.lineWidth=1
    for(let i=0;i<n;i++){const x=p.a+i*dx,h=f(x);sum+=dx*h;ctx.fillRect(X(x),170,dx*unit,-h*unit);ctx.strokeRect(X(x),170,dx*unit,-h*unit)}
    for(let i=0;i<=1024;i++)exact+=f(p.a+i*(p.b-p.a)/1024)*(i===0||i===1024?1:i%2?4:2)
    exact*=(p.b-p.a)/3072
    curve(x=>[x,f(x)],-scale*2,scale*2,blue)
    dot(X(p.a),170);dot(X(p.b),170)
    o.textContent='左和 '+fmt(sum)+'   积分 ≈ '+fmt(exact)+'   误差 '+fmt(abs(sum-exact))
   }else if(r==='function'){
    curve(x=>[x,f(x)],start,end,green,2.5,1200);dot(X(t),Y(f(t)));o.textContent='x = '+fmt(t)+'   f(x) = '+fmt(f(t))
   }else if(r==='geometry'){
    const pts=w.points.map(([x,y],i)=>[p['x'+i]??x,p['y'+i]??y])
    pts.forEach((q,i)=>{seg(q,pts[(i+1)%pts.length]);dot(X(q[0]),Y(q[1]))})
    o.textContent='拖动点  '+pts.map(a=>a.map(fmt).join(', ')).join('  ·  ')
   }else if(r==='matrix'){
    const a=1+z*(p.a-1),b=z*p.b,c=z*p.c,d=1+z*(p.d-1),M=(x,y)=>[a*x+b*y,c*x+d*y]
    for(let i=-10;i<=10;i++){seg(M(i,-10),M(i,10),'#66b99f');seg(M(-10,i),M(10,i),'#66b99f')}
    for(const [q,col] of [[M(1,0),red],[M(0,1),blue]]){seg([0,0],q,col,4);dot(X(q[0]),Y(q[1]),col)}
    o.textContent='det = '+fmt(a*d-b*c)+'   面积 × '+fmt(abs(a*d-b*c))
   }else if(surface||washer){
    const h=p.yaw??.6,v=p.pitch??.48
    function proj(x,y,z){let a=x*cos(h)-y*sin(h),b=x*sin(h)+y*cos(h);return [a+(washer?scale*.38:0),z*cos(v)-b*sin(v)]}
    if(washer){
     const pt=(x,a,R)=>proj(x-(start+end)/2,R*cos(a),R*sin(a))
     for(let i=0;i<=24;i++){const x=start+(end-start)*i/24;for(const R of [f,g])curve(a=>pt(x,a,R(x)),0,tau*z,R===f?'#71bda7':'#a1aede',1,60)}
     for(let j=0;j<16;j++)curve(x=>pt(x,tau*z*j/15,f(x)),start,end,green,1,40)
     for(const R of [f,g])curve(a=>pt(t,a,R(t)),0,tau,R===f?red:blue,3,80)
     for(let i=0;i<100;i++){const x=start+(end-start)*i/100;line(12+i*1.5,245-f(x)*unit,12+i*1.5,245-g(x)*unit,'#82c7ae',2)}
     line(10,245,164,245,blue);line(12+150*z,245-f(t)*unit,12+150*z,245-g(t)*unit,red,4)
     label('x = '+fmt(t),14,272);o.textContent='R = '+fmt(f(t))+'   r = '+fmt(g(t))+'   V = π ∫['+start+', '+end+'] (('+w.expression+')² − ('+(w.inner||0)+')²) dx'
    }else{
     const pt=(x,y)=>proj(x,y,F({...p,x,y,t}))
     for(let i=0;i<=26;i++){const a=start+(end-start)*i/26;curve(b=>pt(a,b),start,end,green,1.5,44);curve(b=>pt(b,a),start,end,blue,1,44)}
     o.textContent='z = '+w.expression
    }
   }else if(r==='steps'){
    const i=Math.round(z*(w.steps.length-1));label('STEP '+(i+1),24,55,green)
    for(let j=0;j<9;j++)label(w.steps[i].slice(28*j,28*j+28),24,98+j*25)
    o.textContent=w.steps[i]
   }else{
    const sim=r==='pid'?response(p):null,a=sim?sim.y:w.data,hi=max(...a,1)*1.08,lo=min(...a,0),y=v=>310-280*(v-lo)/(hi-lo)
    for(let i=0;i<=5;i++){line(46,30+i*56,590,30+i*56);label(fmt(hi-(hi-lo)*i/5).slice(0,5),1,35+i*56)}
    if(sim){line(46,y(1),590,y(1),red,2);label('0 s',46,333);label('20 s',546,333)}
    for(let i=1;i<a.length;i++)line(46+540*(i-1)/(a.length-1),y(a[i-1]),46+540*i/(a.length-1),y(a[i]),green,3)
    o.textContent=sim?'相对目标超调 '+fmt(max(0,sim.peak-1)*100)+'% · 调节 '+(sim.last>=3999?'未稳定':fmt((sim.last+1)*.005)+' s')+' · 20 s 误差 '+fmt(sim.error):'均值 '+fmt(a.reduce((s,x)=>s+x,0)/a.length)
   }
  }catch(e){o.textContent=e.message}
 }
 const interactive=integral||surface||washer||r==='geometry'||custom
 if(interactive)cv.classList.add('interactive')
 cv.onpointerdown=e=>{
  if(!interactive||!e.isPrimary)return
  const x=(e.offsetX/cv.clientWidth*600-300)/unit,y=(170-e.offsetY/cv.clientHeight*340)/unit
  drag={x,y,yaw:p.yaw??.6,pitch:p.pitch??.48,idPointer:e.pointerId,sx:e.clientX,sy:e.clientY,
   pending:e.pointerType==='touch'&&!cv.closest('.expanded')&&!document.body.classList.contains('export')}
  if(integral)drag.id=abs(p.a-x)<abs(p.b-x)?'a':'b'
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
