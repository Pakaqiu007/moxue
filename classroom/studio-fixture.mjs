export const stem=[
 {docId:'speed',name:'运动实验',location:'第 2 页',kind:'file',text:'小车沿直线正向运动，初速度为零，前三秒匀加速，加速度为每秒平方二米。第三秒末速度是每秒六米。速度时间图像下的面积给出位移。'},
 {docId:'stop',name:'制动笔记',location:'第 7 页 · 段 2',kind:'note',noteId:'book',pageId:'real-id',pageIndex:6,text:'小车随后立刻匀减速，速度由每秒六米均匀减小到零，历时两秒，停车后保持静止。每段匀变速的平均速度等于初末速度的算术平均值。全程平均速度等于总位移除以总时间。'}
]
export const arts=[
 {docId:'north',name:'甲地志',location:'第 3 页',kind:'file',text:'虚构的临河镇在丰水季开通水运，运粮费用下降。枯水季河床裸露，渡口关闭，村民只能绕行山路。修建码头后装卸更快，但河水不足时仍无法通航。'},
 {docId:'south',name:'乙访谈',location:'段落 4',kind:'file',text:'虚构的石桥村全年可走山路，路程较长而且车费偏高。村民合资修桥缩短了路线，雨季山坡落石仍可能阻断交通。两村商议在丰水季共享码头，其余季节共同维护山路。'}
]
export const skip={docId:'other',name:'禁止发送',location:'第 8 页',text:'EXCLUDED_NEVER_SEND'}
export const opts=kind=>({kind,count:kind==='map'?5:3,language:'简体中文',level:kind==='quiz'?'挑战':'进阶',picture:kind==='cards',focus:kind==='quiz'?'计算三秒加速后再制动两秒的分段位移和全程平均速度，辨析速度与位移。':'比较两地运输策略、季节限制与工程措施的作用边界。'})
export const rowsFor=kind=>kind==='quiz'?stem:arts
export const sample=(kind,rows=rowsFor(kind))=>{
 const make=(i,extra)=>({refs:[i%2?'S4':'S1'],...extra})
 return kind==='quiz'?{title:'两段运动',items:[
  make(0,{q:'加速阶段位移？',choices:['9 m','6 m','3 m','18 m'],answer:0,why:'三角形面积为 3×6÷2 = 9 m。'}),
  make(1,{q:'制动阶段位移？',choices:['9 m','6 m','3 m','12 m'],answer:1,why:'平均 3 m/s，持续 2 s，位移 6 m。'}),
  make(1,{q:'前五秒平均速度？',choices:['1 m/s','2 m/s','3 m/s','6 m/s'],answer:2,why:'两段共走 15 m，除以 5 s 为 3 m/s。',refs:['S1','S4','S6']})
 ]}:kind==='cards'?{title:'通行瓶颈',items:[
  make(0,{q:'码头为何难解冬旱？',back:'只能加快装卸。',why:'水位过低时船只仍会搁浅。',figure:['水位低','船只停运'] ,refs:['S2','S3']}),
  make(1,{q:'桥梁解决了什么？',back:'缩短运输距离。',why:'坡上落石风险仍在。',figure:['新桥','里程缩短'],refs:['S5']}),
  make(0,{q:'丰水时宜选何种运输？',back:'宜走水路。',why:'运粮成本较低。',figure:['丰水','可通船','费用降低']})
 ]}:{title:'交通方案',items:['临河镇','码头提效','石桥村','桥梁缩短里程','联合维护山道'].map((q,i)=>make(i<2?0:1,{q,parent:[0,1,0,3,3][i],refs:[['S1','S2'],['S3'],['S4'],['S5'],['S6']][i],why:['季节决定通航','只改善装卸效率','主要依靠陆路','落石风险仍在','枯水期协作保通'][i]}))}
}
