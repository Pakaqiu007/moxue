import {physicsMath} from './physics.js'
// Keep row and cell boundaries intact until KaTeX receives the whole formula.
// A line of a matrix is NOT a Markdown paragraph or a table.
const env='matrix|pmatrix|bmatrix|Bmatrix|vmatrix|Vmatrix|smallmatrix|array|aligned|alignedat|align\\*?|eqnarray|cases|dcases|gathered|split'
const hiddenEscapes=s=>s
 .replace(/\f(rac|orall)/g,'\\f$1')
 .replace(/\t(heta|an|au|imes|ext|riangle|ilde|op|o(?=\b|[^a-z]))/g,'\\t$1')
 .replace(/\x08(eta|egin|inom|ar|m|ig|oldsymbol|oxed)/g,'\\b$1')
 .replace(/\r(ight|ho|m(?=\b|\{))/g,'\\r$1')
const whole=new RegExp('\\\\begin\\{('+env+')\\}[\\s\\S]*?\\\\end\\{\\1\\}','g')
const atom=/\\(?:frac|dfrac|tfrac|int|iint|oint|sum|prod|sqrt|lim|partial|nabla|infty|theta|alpha|beta|gamma|delta|lambda|omega|pi|sin|cos|tan|ln|log|exp|cdot|times|pm|le|leq|ge|geq|ne|neq|notin|in|ni|cup|cap|subset|subseteq|supseteq|emptyset|forall|exists|mapsto|pm|mp|sim|approx|to|rightarrow|Rightarrow|Leftrightarrow|left|right|vec|hat|bar|text|mathrm|mathbb|mathcal|mathbf|mathsf|boldsymbol|det|top|bot|perp|parallel|oplus|otimes|cdots|vdots|ddots|dots|ldots|ell|mu|nu|rho|tau|sigma|phi|psi|varphi|epsilon|varepsilon|vartheta|eta|zeta|kappa|Delta|Gamma|Sigma|Phi|Omega|Lambda|Pi|begin|end|xrightarrow|binom)(?![a-zA-Z])/
const delimited=/\$\$[\s\S]*?\$\$|\\\[[\s\S]*?\\\]|\\\([\s\S]+?\\\)|\$(?!\$)(?:[^$\\]|\\.)+?\$/g
const physical=/\\(?:dv|pdv|grad|laplacian|curl|divergence|SI|qty|si|num|unit|vb|abs|norm|ket|bra|braket|bm|iii?int|oii?int|hbar|dot|ddot|partialderivative|derivative|dd|Re|Im|overline|overrightarrow|lVert|langle|exp|bar|hat|Pr|nu|chi|tau|upsilon|varepsilon|pm|pmod|star|nexists|overset|underset|xleftarrow|xRightarrow|xleftrightarrow|xlongequal|Theta|Psi|Xi|Upsilon|exists|leqslant|geqslant|therefore|because|operatorname|quad|qquad|circ|degree|binom|mathfrak|mathscr|oplus|otimes|odot|land|lor|neg|bigcup|bigcap|lfloor|lceil|triangle|angle|rightarrow|leftarrow|leftrightarrow|parallel|partial)(?![a-zA-Z])/
const isMath=value=>atom.test(value)||physical.test(value)
function repair(value){
 let s=hiddenEscapes(value)
 // A double slash after a cell is a row break. Only unescape an entire
 // double-encoded environment, never selectively eat a row starting in TeX.
 if(/\\\\begin\{/.test(s)&&/\\\\end\{/.test(s)&&!/(^|[^\\])\\begin\{/.test(s))s=s.replace(/\\\\/g,'\\')
 if(!s.includes('\\begin{'))s=s.replace(/\\\\(?=[a-zA-Z])/g,'\\')
 return physicsMath(s.replace(/\\begin\{(align|align\*|eqnarray)\}/g,'\\begin{aligned}').replace(/\\end\{(align|align\*|eqnarray)\}/g,'\\end{aligned}'))
}
const block=(s,display)=>display?'\\['+s.trim()+'\\]':'\\('+s.trim()+'\\)'
export function normalizeMath(value){
 if(typeof value!=='string'||!value)return ''
 let s=hiddenEscapes(value)
  .replace(/\\(begin|end)\s+\{/g,'\\$1{')
  .replace(/\\{2}([()[\]])/g,(m,c,i,all)=>all.includes('\\begin{')?m:'\\'+c)
  .replace(/\x60(\$\$?[^$\x60]+?\$\$?|\\\[[^\x60]+?\\\]|\\\([^\x60]+?\\\))\x60/g,'$1')
  .replace(/\x60([^\x60\n]+)\x60/g,(v,raw)=>isMath(raw)?block(raw,false):v)
 const saved=[]
 const protect=m=>'\uE090'+(saved.push(m)-1)+'\uE091'
 s=s.replace(/\x60{3}(?:latex|tex|math)[ \t]*\r?\n([\s\S]*?)\x60{3}/gi,(_,raw)=>block(raw.trim().replace(/^\$\$?|\$\$?$/g,''),true))
 s=s.replace(/\x60{3}[\s\S]*?\x60{3}|\x60[^\x60\n]+\x60/g,protect)
 s=s.replace(delimited,m=>{
  const n=m.startsWith('$')&&!m.startsWith('$$')?1:2
  let raw=repair(m.slice(n,-n))
  // Preserve a literal $price ... $price pair in prose.
  if(!raw.trim()||(n===1&&raw.includes('\n')&&!/\\begin\{|[=&]/.test(raw)))return protect(m)
  return protect(block(raw,m.startsWith('$$')||m.startsWith('\\[')||raw.includes('\n')||raw.includes('\\begin{')))
 })
 if(s.includes('\\\\begin{')&&s.includes('\\\\end{'))s=repair(s)
 // Bare display lines often contain a matrix equality or a row operation.
 // Keep the whole line together, including the operator between matrices.
 s=s.replace(/^[^\r\n\uE090\uE091]*\\begin\{[^\r\n\uE090\uE091]*$/gm,line=>{
  if(!line.includes('\\end{')||/[\u3400-\u9fff]|\x60/.test(line))return line
  const starts=line.match(/\\begin\{/g)?.length,ends=line.match(/\\end\{/g)?.length
  return starts===ends?protect(block(repair(line),true)):line
 })
 // Include an adjacent left/right delimiter so it is not parsed in isolation.
 s=s.replace(new RegExp('(?:\\\\left\\s*(?:[\\[(|.]|\\\\[a-zA-Z]+|\\\\\\{)\\s*)?'+whole.source+'(?:\\s*\\\\right\\s*(?:[\\])|.]|\\\\[a-zA-Z]+|\\\\\\}))?','g'),m=>protect(block(repair(m),true)))
 s=s.replace(/(?:\\(?:[a-zA-Z]+|[!,;:% #&{}_|])|[A-Za-z0-9_{}^()+\-*/=.,:<>|!'[\] \t])+/g,m=>{
  if(!isMath(m)||m.includes('\\begin{')||m.includes('\\end{'))return m
  // Do not feed explanatory prose and its surrounding punctuation to math mode.
  const raw=m.trim()
  return m.replace(raw,()=>block(repair(raw),false))
 })
 return s.replace(/\uE090(\d+)\uE091/g,(m,i)=>saved[i]??m)
  .replace(/\\\][。．](?=\s*(?:\n|$))/g,'\\]')
}
export function shieldMath(value){
 const slots=[]
 const normalized=normalizeMath(value)
 let marker='MXFORMULA'
 while(normalized.includes(marker))marker+='X'
 const text=normalized.replace(delimited,m=>marker+(slots.push(m)-1)+'END')
 const re=new RegExp(marker+'(\\d+)END','g')
 return {text,restore:s=>s.replace(re,(m,i)=>slots[i]??m)}
}
