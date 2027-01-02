// A finite, serializable grammar. No user script or network is involved in drawing a diagram.
const palette={ink:'#25344a',muted:'#788aa1',blue:'#215fcb',teal:'#087d74',amber:'#b35a08',red:'#c24137'}
const number=x=>Number.isFinite(x)&&Math.abs(x)<=2400
const color=k=>k===undefined||typeof k==='string'&&Object.hasOwn(palette,k)
const caption=s=>typeof s==='string'&&s.trim().length>0&&s.length<=60&&!/[\x00-\x1F]/.test(s)
export function diagramOps(ops){
 const bad=()=>{throw Error('示意图需要有效的坐标与标注')}
 if(!Array.isArray(ops)||!ops.length||ops.length>150)bad()
 return ops.map(op=>{
  if(!Array.isArray(op)||typeof op[0]!=='string')bad()
  const [kind,x,y,a,b,c,d]=op
  if(kind==='poly'){
   if(!Array.isArray(x)||x.length<3||x.length>50||!x.every(p=>Array.isArray(p)&&p.length===2&&p.every(number))||!color(y)||op.length>3)bad()
   return op
  }
  if(!number(x)||!number(y))bad()
  if(kind==='dot'&&op.length<=4&&color(a))return op
  if(kind==='label'&&op.length<=5&&caption(a)&&color(b))return op
  if(!number(a))bad()
  if(kind==='circle'&&op.length<=5&&a>0&&color(b))return op
  if(!number(b))bad()
  if(kind==='arc'&&op.length<=7&&a>0&&number(c)&&color(d))return op
  if(!color(c))bad()
  if(kind==='rect'&&op.length<=6&&a>0&&b>0)return op
  if(kind==='line'&&op.length<=7&&(d===undefined||d==='dash'))return op
  if(kind==='arrow'&&op.length<=7&&(d===undefined||caption(d)))return op
  bad()
 })
}
export function drawDiagram(box,w){
 const stage=document.createElement('div');stage.className='stage'
 const cv=document.createElement('canvas')
 cv.width=1800;cv.height=1080;cv.setAttribute('role','img');cv.setAttribute('aria-label',[w.title,...w.ops.map(o=>o[0]==='label'?o[3]:o[0]==='arrow'?o[6]:'').filter(Boolean)].join('，'))
 stage.append(cv);box.append(stage)
 const ctx=cv.getContext('2d')
 ctx.scale(3,3);ctx.lineCap='round';ctx.lineJoin='round'
 ctx.fillStyle='#fff';ctx.fillRect(0,0,600,360)
 const annotations=[],obstacles=[]
 function paint(ink,fill=false){
  ctx.strokeStyle=ink
  if(fill){ctx.fillStyle=ink+'18';ctx.fill()}
  ctx.stroke()
 }
 for(const [k,x,y,a,b,c,d] of w.ops){
  ctx.beginPath();ctx.lineWidth=2.3;ctx.setLineDash([])
  if(k==='poly'){
   ctx.moveTo(...x[0]);x.slice(1).forEach(p=>ctx.lineTo(...p))
   ctx.closePath();paint(palette[y]||palette.blue,true)
  }else if(k==='circle'||k==='dot'){
   const ink=palette[k==='dot'?a:b]||palette.blue
   ctx.arc(x,y,k==='dot'?4.5:a,0,2*Math.PI)
   if(k==='dot'){ctx.fillStyle=ink;ctx.fill();obstacles.push([x-7,y-7,x+7,y+7])}
   else paint(ink,true)
  }else if(k==='arc'){
   ctx.arc(x,y,a,b*Math.PI/180,c*Math.PI/180);paint(palette[d]||palette.blue)
  }else if(k==='rect'){
   ctx.rect(x,y,a,b);paint(palette[c]||palette.blue,true)
  }else if(k==='label')annotations.push([x,y,a,palette[b]||palette.ink])
  else{
   const ink=palette[c]||palette.ink
   if(d==='dash'){ctx.setLineDash([7,6]);ctx.lineWidth=1.8}
   if(k==='arrow')ctx.lineWidth=3.2
   ctx.moveTo(x,y);ctx.lineTo(a,b);paint(ink)
   if(k==='arrow'){
    const angle=Math.atan2(b-y,a-x),len=Math.min(13,Math.hypot(b-y,a-x)*.35)
    ctx.beginPath();ctx.moveTo(a,b)
    for(const i of [-.39,.39])ctx.lineTo(a-len*Math.cos(angle+i),b-len*Math.sin(angle+i))
    ctx.closePath();ctx.fillStyle=ink;ctx.fill()
    obstacles.push([a-8,b-8,a+8,b+8])
    if(d)annotations.push([a+Math.cos(angle)*18,b+Math.sin(angle)*21,d,ink])
   }
  }
 }
 ctx.font='600 20px system-ui,sans-serif';ctx.textAlign='center';ctx.textBaseline='middle'
 for(const [x,y,text,ink] of annotations){
  const width=Math.min(550,ctx.measureText(text).width),half=width/2+6
  let best,cost=Infinity
  for(const [i,[dx,dy]] of [[0,0],[0,-30],[0,30],[half+10,0],[-half-10,0],[0,-60],[0,60]].entries()){
   const u=Math.min(592-half,Math.max(8+half,x+dx)),v=Math.min(337,Math.max(23,y+dy))
   const rect=[u-half,v-14,u+half,v+14]
   const score=obstacles.filter(([l,t,r,b])=>l<rect[2]&&r>rect[0]&&t<rect[3]&&b>rect[1]).length*2000+i*10+Math.hypot(u-x,v-y)
   if(score<cost){best=[u,v,rect];cost=score}
  }
  const [u,v,rect]=best;obstacles.push(rect)
  ctx.lineWidth=6;ctx.strokeStyle='#ffffffee';ctx.strokeText(text,u,v,width)
  ctx.fillStyle=ink;ctx.fillText(text,u,v,width)
 }
 return cv
}
