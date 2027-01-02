// Convert only a bounded list of common physics shorthands. Other notation is
// left for KaTeX. This never defines commands or invokes code from the reply.
const units={"metre":"m","meter":"m","second":"s","kelvin":"K","gram":"g","kilogram":"kg","ampere":"A","mole":"mol","candela":"cd","steradian":"sr","radian":"rad","volt":"V","watt":"W","joule":"J","ohm":"\\Omega ","farad":"F","coulomb":"C","hertz":"Hz","newton":"N","pascal":"Pa","lux":"lx","tesla":"T","weber":"Wb","henry":"H","siemens":"S","electronvolt":"eV","minute":"min","hour":"h","litre":"L","liter":"L","day":"d","decibel":"dB","percent":"\\%","degreeCelsius":"{}^\\circ C","celsius":"{}^\\circ C","degree":"{}^\\circ ","angstrom":"Å","secondarc":"″","kilo":"k","mega":"M","giga":"G","tera":"T","milli":"m","micro":"\\mu ","centi":"c","deci":"d","nano":"n","pico":"p","femto":"f","per":"/","squared":"^{2}","cubed":"^{3}","kg":"kg","km":"km","cm":"cm","mm":"mm","ms":"ms","mA":"mA","kHz":"kHz","Hz":"Hz","kV":"kV","eV":"eV","MeV":"MeV","nm":"nm","mV":"mV","uF":"\\mu F","g":"g","m":"m","s":"s","A":"A","V":"V","N":"N","J":"J","W":"W","T":"T","K":"K","F":"F","C":"C","Pa":"Pa","mol":"mol"}
const prefix=new Set('kilo mega giga tera milli micro centi deci nano pico femto'.split(' '))
function dimensions(s){
 let prev=-1,join=true
 return s.replace(/\\([A-Za-z]+)/g,(token,name,at)=>{
  const gap=prev===at&&!join&&!['per','squared','cubed'].includes(name)?'\\,':''
  join=prefix.has(name)||name==='per';prev=at+token.length
  return gap+(Object.hasOwn(units,name)?units[name]:token)
 })
}
const scientific=s=>s.trim().replace(/^([+\-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+))\s*[eE]\s*([+\-]?[0-9]+)$/,'$1\\times 10^{$2}')
function braces(s,start){
 while(start<s.length&&s[start]===' ')start++
 if(s[start]!=='{')return null
 let depth=1
 for(let i=start+1;i<Math.min(s.length,start+4096);i++){
  if(s[i]==='\\'){i++;continue}
  if(s[i]==='{')depth++
  if(s[i]==='}'&&--depth===0)return [s.slice(start+1,i),i+1]
 }
 return null
}
const simple={grad:'\\nabla ',laplacian:'\\nabla^2 ',curl:'\\nabla\\times ',divergence:'\\nabla\\cdot ',dd:'\\mathrm{d}',ii:'\\mathrm{i}',ee:'\\mathrm{e}',vb:'\\mathbf',ohm:'\\Omega ',rank:'\\operatorname{rank}',tr:'\\operatorname{tr}',span:'\\operatorname{span}',sech:'\\operatorname{sech}',arccot:'\\operatorname{arccot}',degree:'{}^\\circ '}
const pairs={abs:['|','|'],norm:['\\lVert ','\\rVert '],floor:['\\lfloor ','\\rfloor '],ceil:['\\lceil ','\\rceil ']}
export function physicsMath(source){
 if(!source.includes('\\')||source.length>32000)return source
 let s=source
 // Inner terms can themselves contain a shorthand. Limit the expansion size and depth.
 for(let pass=0;pass<4;pass++){
  const tokens=/\\([A-Za-z]+)(?:\s*\[([1-9]\d?|[a-zA-Z])\])?/g
  let last=0,m,output='',count=0
  while((m=tokens.exec(s))&&count++<512){
   const cmd=m[1]
   if(!/^(?:dv|pdv|derivative|partialderivative|qty|si|SI|num|unit|abs|norm|floor|ceil)$/.test(cmd))continue
   const fst=braces(s,tokens.lastIndex)
   if(cmd==='qty'&&!fst&&/^[([]/.test(s.charAt(tokens.lastIndex))){
    output+=s.slice(last,m.index);last=tokens.lastIndex;continue
   }
   if(!fst)continue
   let result='',end=fst[1]
   if(Object.hasOwn(pairs,cmd)){
    const [left,right]=pairs[cmd];result='\\left'+left+fst[0]+'\\right'+right
   }else if(cmd==='num')result=scientific(fst[0])
   else if(cmd==='si'||cmd==='unit')result='\\mathrm{'+dimensions(fst[0])+'}'
   else if(cmd==='qty'||cmd==='SI'){
    const snd=braces(s,fst[1]);if(!snd)continue
    result=scientific(fst[0])+'\\,\\mathrm{'+dimensions(snd[0])+'}';end=snd[1]
   }else{
    const snd=braces(s,fst[1]),d=cmd.startsWith('p')?'\\partial ':'\\mathrm{d}',power=m[2]?'^{'+m[2]+'}':''
    result='\\frac{'+d+power+(snd?fst[0]:'')+'}{'+d+(snd||fst)[0]+power+'}'
    if(snd)end=snd[1]
   }
   output+=s.slice(last,m.index)+result;last=end;tokens.lastIndex=end
  }
  if(!last)break
  s=output+s.slice(last)
  if(s.length>64000)return source
 }
 return s.replace(/\\([A-Za-z]+)/g,(original,name)=>Object.hasOwn(simple,name)?simple[name]:original)
}
