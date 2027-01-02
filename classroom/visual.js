// An answer's format is a property of this turn, not of the previous widget.
// Preserve the user's last choice separately so a one-off request never changes it.
const onlyText=/(?:不要|不用|无需|别|不需要)(?:再|任何)?(?:给我)?(?:绘图|画图|配图|出图|生成图)|只(?:用|要|需)(?:纯)?(?:文字|文本|公式)|纯文字|text only/i
const still=/(?:静态|静图|一张图|一幅图|张示意图|只(?:看|要|需)(?:一张)?图|(?:不要|不用|无需|别|不加|不需要|不想要|去掉|取消|移除|关闭|关掉)(?:加|带|这些|任何|再|多余的|那些|的|用|给我|\s)*(?:滑[块杆]|控件|播放|动态|动图|动画|交互|参数)|static (?:plot|image|diagram)|no (?:slider|animation|controls))/i
const interact=/(?:动手|能调|可调|交互|动态|动画|播放|拖动|滑[块杆]|演示变化|旋转视角|随.{1,8}变化|调节|探索参数|interactive|slider|animate)/i
const single=/(?:只|仅|一个|单个|唯一).{0,16}(?:滑[块杆]|调(?:整|节)?|改变|拖动|变化)|(?:调节|拖动|改变).{0,12}(?:就行|即可)/
export function requestStyle(text,selected='auto'){
 if(selected==='text'||selected==='socratic'||onlyText.test(text))return 'text'
 if(selected==='static')return 'static'
 const compact=text.replace(/[\s，。,、；]+/g,'')
 const withoutPlayback=compact.replace(/(?:不要|不用|无需|不需要|别|关闭|去掉)(?:自动)?(?:播放|动画)/g,'')
 // “一张图” describes the quantity. An explicit slider request can refine it.
 const intent=withoutPlayback.replace(/一[张幅]图/g,'')
 if(still.test(intent)||/no (?:slider|animation|controls)|static (?:plot|image|diagram)/i.test(text))return 'static'
 if(interact.test(withoutPlayback))return 'demo'
 if(still.test(withoutPlayback))return 'static'
 if(withoutPlayback!==compact)return 'static'
 if(selected==='demo')return 'demo'
 return 'auto'
}
export function visualControls(w){
 const {renderer:r,expression,xExpr,aux,inner}=w
 const ids=[expression,xExpr,aux,inner].join(' ').match(/[A-Za-z]\w*/g)||[]
 const js=r==='custom'?(w.js||'').replace(/\/\/[^\n]*|\/\*[\s\S]*?\*\//g,''):''
 const dynamic=/\bp\s*\[(?!\s*["'])/.test(js)||/\b(?:Object\.(?:keys|values|entries)\s*\(\s*p\b|(?:let|const|var)\s*\{[^}]+\}\s*=\s*p\b)/.test(js)
 return w.controls.filter(c=>r==='custom'?dynamic||new RegExp('\\bp\\s*(?:\\??\\.\\s*'+c.id+'\\b|\\[\\s*["\\x27]'+c.id+'["\\x27]\\s*\\])').test(js):ids.includes(c.id))
}
export function canExplore(w){
 if(['diagram','formula','chart','mindmap'].includes(w.renderer))return false
 if(w.renderer==='custom')return !!(visualControls(w).length||/\b(?:point|t)\b/.test(w.js)||w.animate)
 return w.renderer!=='function'||visualControls(w).length>0||!!w.animate||/\bt\b/.test(w.expression)
}
function requestedParameter(text,w){
 const hits=visualControls(w).filter(c=>(c.label&&text.includes(c.label))||new RegExp('(?:^|[^a-zA-Z])'+c.id+'(?![a-zA-Z])').test(text))
 if(hits.length===1)return hits[0].id
 if(w.renderer==='integral'){
  if(/矩形|分割|分段|等分|\bn\b/i.test(text))return 'n'
  if(/下限|左端点/.test(text))return 'a'
  if(/上限|右端点/.test(text))return 'b'
 }
 if(w.renderer==='polar'&&/极角|角度|θ|theta/i.test(text))return 'time'
 if(w.renderer==='matrix')return 'time'
 return visualControls(w)[0]?.id
}
export function configureVisual(w,style,text){
 const r=w.renderer
 if(/(?:不需要|不用|不要|无需|去掉|别)(?:自动)?(?:播放|动画)/.test(text))w.animate=false
 if(r==='formula'||r==='diagram')return
 const mode=style==='auto'&&w.presentation?w.presentation:
  style==='demo'?'interactive':style==='static'?'still':
  visualControls(w).length||w.animate===true||['steps','mindmap'].includes(r)||(r==='custom'&&/\b(?:point|t)\b/.test(w.js))?'interactive':'still'
 w.presentation=mode==='interactive'&&(canExplore(w)||r==='mindmap')?'interactive':'still'
 if(style==='demo'&&single.test(text)){
  const field=requestedParameter(text,w)
  if(field)w.adjust=[field]
 }
}
export const visualGuide='\n本轮为苏格拉底引导。一次只推进一步，只给一个关键观察和一个追问，图里也不写最终答案或后续推导。看不清时请学生核对。'
export const visualRules=[
 '按学习目的决定呈现。能用两句话说清就只写文字和公式。空间关系、受力、几何构型、函数形状、已有结果对比，用一张静态图。只有确实要改变一个量或观察过程才用交互。用户只想看图时不要推荐或生成多余的滑块。',
 '每图声明 presentation 为 still 或 interactive。参数调整用 adjust，例如积分只调矩形数时写 "adjust":["n"]，上下限为 a、b。仅需滑块就关闭 animate。参数须真正参与计算。追问修改图形能 patch 就沿用参数和 id。普通求值、矩阵与行列式排版用 LaTeX，禁止拿 2×2 变换演示代替矩阵公式。',
 '受力、辅助线、向量、构造关系优先用静态 diagram。画布 600×360，横向为 x，向下为 y，边缘留 24 像素，标注不要互相遮挡。ops 是指令数组，颜色可选 blue/teal/amber/red/ink/muted。示例 {"renderer":"diagram","title":"受力方向","ops":[["rect",250,140,100,72,"muted"],["arrow",300,176,300,298,"red","重力 G"],["arrow",300,176,300,54,"teal","支持力 N"],["line",90,212,510,212,"ink"]]}。还支持 ["line",x1,y1,x2,y2,"muted","dash"]、["circle",x,y,半径,"blue"]、["dot",x,y,"ink"]、["poly",[[x,y],[x,y],[x,y]],"blue"]、["arc",x,y,半径,起始角度,结束角度,"blue"]、["label",x,y,"文字","ink"]。避免多余文字、图片网址或 HTML。'
].join('\n')
