(()=>{
// 以 16 格画布绘制样稿图标
const glyphs={
 camp:'4c3022:7 1 2 1,6 2 4 1,5 3 6 1,4 4 8 1,3 5 10 1,2 6 12 1,1 7 14 2,3 9 10 6;bd6836:7 2 2 1,6 3 4 1,5 4 6 1,4 5 8 1,3 6 10 1,2 7 12 1;e8a456:6 4 2 1,5 5 2 1,4 6 2 1;f4d39c:4 9 8 5;784227:7 10 3 5;ffc053:5 10 1 2,8 12 1 1;5c8544:1 13 3 2,12 12 3 3;95bf54:1 13 2 1,13 12 2 1',
 person:'4b3225:4 1 8 1,3 2 10 7,4 9 8 1,2 11 12 4;855337:4 2 8 5;be8054:5 2 3 1,4 3 1 2;efb477:4 5 8 3,5 8 6 1;4e3123:5 5 1 2,10 5 1 2;bf7448:7 7 2 1;27664d:3 11 10 4;4c966e:3 11 4 1,3 12 1 3;f0bd73:6 10 4 2,7 12 2 1',
 pick:'453225:2 13 2 2,3 12 2 2,4 11 2 2,5 10 2 2,6 9 2 2,7 8 2 2,8 7 2 2,9 6 2 2,10 5 2 2,3 2 8 2,8 3 5 3,11 5 3 7;879495:4 2 6 1,8 3 3 1,10 4 2 1,11 5 2 2,12 7 1 4;dce3d5:4 1 6 1,10 2 2 1,12 3 1 2,13 5 1 5;d2984b:2 13 1 1,3 12 1 1,4 11 1 1,5 10 1 1,6 9 1 1,7 8 1 1,8 7 1 1,9 6 1 1,10 5 1 1',
 flower:'33613d:7 4 1 7,3 6 2 2,5 7 2 2,8 7 2 2,10 6 3 2;7da243:3 6 2 1,5 7 1 1,10 6 2 1;ae4226:5 2 6 2,6 1 4 5;ef8055:6 1 2 2,5 2 2 1;ffcf64:7 3 2 2;683b27:2 9 12 2,3 11 10 4;b85a36:3 9 10 1,4 11 8 3;efaa68:4 9 4 1,5 11 1 2',
 brick:'592d20:1 3 14 11;c86b42:2 4 5 2,8 4 6 2,2 7 2 3,5 7 6 3,12 7 2 3,2 11 5 2,8 11 6 2;ec995b:2 4 5 1,8 4 6 1,5 7 6 1,2 11 5 1;994630:5 9 6 1,12 9 2 1,8 12 6 1',
 bottle:'472f29:5 1 6 3,6 4 4 4,4 7 8 2,3 9 10 5,5 14 6 1;d38c49:6 1 4 2;e2efdb:7 4 2 4,5 8 6 5,4 9 8 4;944675:5 10 6 3,6 13 4 1;d76893:4 9 8 2;ffffff:5 9 1 2,6 8 1 1',
 wall:'453a32:1 3 3 5,6 3 4 5,12 3 3 5,1 6 14 9;87877d:2 3 2 4,7 3 2 4,13 3 2 4,2 6 12 1,2 8 5 2,8 8 6 2,2 11 2 3,5 11 6 3,12 11 2 3;c0bdaa:2 3 2 1,7 3 2 1,13 3 2 1,2 8 5 1,5 11 6 1',
 path:'527543:1 6 14 8;859d44:2 4 9 3,2 10 4 2,12 8 3 3;916139:3 13 8 2,5 11 7 2,7 9 6 2,8 7 4 2,7 5 4 2,6 3 3 2;dab87c:3 13 7 1,5 11 6 2,7 9 5 2,8 7 3 2,7 5 3 2,6 3 2 2',
 tree:'553a20:6 8 4 7;95633a:7 8 1 6;284931:2 7 12 4,4 4 8 3,6 1 4 3;528448:2 7 11 2,4 4 7 3,6 1 3 3;9bb350:2 7 4 1,4 4 3 1,6 1 2 1',
 food:'7b441d:2 7 12 5,4 5 9 8,6 4 5 1;d39139:3 7 10 4,5 5 7 6;ffcf70:3 7 2 2,5 5 6 2,9 7 3 1;ab5e29:5 7 1 2,8 6 1 2,11 5 1 2'
}
window.art=(id,size=32)=>`<svg aria-hidden="true" width="${size}" height="${size}" viewBox="0 0 16 16" shape-rendering="crispEdges" style="flex:none">${(glyphs[id]||glyphs.camp).split(';').map(e=>{let [color,rects]=e.split(':');return rects.split(',').map(r=>{const[x,y,w,h]=r.split(' ');return `<rect x="${x}" y="${y}" width="${w}" height="${h}" fill="#${color}"/>`}).join('')}).join('')}</svg>`
const S={pop:6,food:511,more:false,auto:true,loading:false,camp:'营地',decor:0,type:0,selected:0,opts:[true,true,true,true,true,false],density:1,style:0,budget:2,workplace:0,tab:0,stop:[false,false,false],names:['矿场','树场','牧场'],counts:[1,1,1],loc:false}
window.rPanel=(key,value)=>{S[key]=value;redraw()}
const btn=(text,fn,primary=false)=>`<button class="${primary?'primary':''}" onclick="${fn}">${text}</button>`
const tabs=(items,k)=>`<div class="row">${items.map((s,i)=>btn(s,`rPanel('${k}',${i})`,S[k]===i)).join('')}</div>`
function popup(title,desc,action,ok='确认'){
 const layer=document.createElement('div')
 layer.id='modal';layer.innerHTML=`<section class="box stack"><h3>${title}</h3><div>${desc}</div><div class="row" style="justify-content:flex-end"><button>返回</button><button class="primary">${ok}</button></div></section>`
 document.getElementById('screen').append(layer);let [cancel,submit]=layer.querySelectorAll('button')
 cancel.onclick=()=>layer.remove();submit.onclick=()=>{action(layer);layer.remove()}
}
window.showInfo=(key)=>{
 const map={stock:['公共食物','可用 '+S.food+' 份。招募一位居民需要 40 份。'],residents:['居民名册','Perry Ashford　农民 · 南田<br>Lucian Dawn　伐木工 · 树场<br>Zara Hale　矿工 · 矿场'],members:['成员名册','领主　NightWalker　在线'],upgrade:['升级聚落','在这里核对下一级的建筑数量要求和领地范围。'],house:['优化居民住所','按现有住房重新分配住所。'],position:['建筑位置','矿场　5586, 63, 1656'],demolish:['安排拆除','居民将拆除这座建筑。请先核对建筑名称。'],recruit:['招募居民',S.pop>=7?'住房不足，请先规划住宅。':'消耗 40 份食物，招募后还剩 '+(S.food-40)+' 份。']}
 const [t,desc]=map[key]
 popup(t,desc,()=>{if(key==='residents')go('citizen');else if(key==='recruit'&&S.pop<7){S.pop++;S.food-=40;redraw();toast('居民已加入营地')}else toast('演示结束，未操作游戏')},key==='residents'?'查看 Perry':key==='recruit'&&S.pop<7?'招募':'知道了')
}
views.home=()=>`<div class="stack">
<div class="row">
${[['person','人口',S.pop+' / 24','居民名册','residents'],['food','公共食物',S.food+' 份','查库存','stock']].map(([icon,label,n,b,k])=>`<div class="box row" style="flex:1;height:94px">${art(icon,50)}<div style="flex:1"><div class="muted">${label}</div><strong style="font-size:28px">${n}</strong></div>${btn(b,`showInfo('${k}')`)}</div>`).join('')}
</div><div class="row between" style="height:37px"><h3>${S.more?'聚落管理':'需要留意'}</h3><span class="muted">7 座建筑已启用</span></div>
${S.more?`<div class="box homegrid">${btn('升级聚落',"showInfo('upgrade')")}${btn('优化居民住所',"showInfo('house')")}${btn('成员名册',"showInfo('members')")}${btn('自治　'+(S.auto?'开启':'关闭'),`rPanel('auto',${!S.auto})`)}${btn('区块加载　'+(S.loading?'开启':'关闭'),`rPanel('loading',${!S.loading})`)}${btn('装饰物设置',"rPanel('decor',1);go('decor')")}</div>`:
`<div class="box stack" style="height:166px;justify-content:center"><div class="row">${art('pick',42)}<div style="flex:1"><h3>矿场　<span class="warn" style="font-size:16px">有 1 处待修</span></h3><p class="muted">仍可采矿</p></div>${btn('查看矿场',"openFacility(0)")}</div>
<div class="row" style="border-top:1px solid #d6c6a2;padding-top:12px">${art('path',42)}<div style="flex:1"><h3>营地旁的通路</h3><p class="muted">正在整地，已完成 2 / 4 格</p></div>${btn('查看工程',"go('works')")}</div></div>`}
<div class="row between" style="margin-top:8px">${btn(S.pop>=7?'住房不足 · 规划住宅':'招募 · 40 份食物',S.pop>=7?"toast('进入住宅规划')":"showInfo('recruit')",true)}${btn('营地',"go('camp')")}${btn('生产建筑',"go('factory')")}${btn('公共工程',"go('works')")}${btn(S.more?'收起管理':'更多管理',`rPanel('more',${!S.more})`)}</div></div>`
window.renamePanel=key=>{
 const prior=key==='camp'?S.camp:S.names[S.workplace]
 popup('修改名称','<input aria-label="名称" maxlength="32" style="width:100%;padding:8px">',el=>{
 let name=el.querySelector('input').value.trim()
 if(!name)return toast('未填写名称，保留原名')
 if(key==='camp')S.camp=name;else S.names[S.workplace]=name
 redraw()
 },'保存');document.querySelector('#modal input').value=prior
}
const safe=s=>s.replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;')
views.camp=()=>`<div class="box row" style="height:233px;padding:30px;gap:32px">${art('camp',138)}<div class="stack" style="min-width:0"><h3 style="font-size:27px;overflow-wrap:anywhere">${safe(S.camp)}</h3><b class="good">可正常使用</b><p>居民在这里休息。要查看公共物资，请打开货车库存。</p><div class="row">${btn('居民名册',"showInfo('residents')",true)}${btn('货车库存',"showInfo('stock')")}</div></div></div><div class="row between" style="margin-top:60px">${btn('返回总览',"go('home')")}<div class="row">${btn('改名',"renamePanel('camp')")}${btn('拆除…',"showInfo('demolish')")}</div></div>`

const sets=[['路灯与路牌','木柱路灯','悬臂路灯','双臂路灯','双层路牌'],['休息与绿化','木长椅','石边花坛','木顶水井','苔石景','手推花车'],['生产与集市','斜顶柴棚','原木垛','木匠操作台','挂钩工具架','晾衣架','堆肥圃','干草垛','晒网架','布篷鱼摊']]
window.dToggle=i=>{S.opts[i]=!S.opts[i];redraw()}
views.decor=()=>`<div class="stack">
<div class="row between">${tabs(['手动布置','自动布置'],'decor')}<span class="muted">装饰物 · 18 种</span></div>
${S.decor===0?`<div class="row" style="height:330px;align-items:stretch">
<div class="stack" style="width:196px;gap:8px">${sets.map((a,i)=>btn(a[0],`rPanel('type',${i})`,S.type===i)).join('')}
<div style="margin-top:auto;align-self:center">${art(['path','flower','camp'][S.type],90)}</div></div>
<div class="box" style="flex:1"><h3>${sets[S.type][0]}</h3><p class="muted" style="margin:5px 0 16px">选择后进入选址，确认前不扣除材料。</p><div style="display:grid;grid-template-columns:1fr 1fr;gap:9px">${sets[S.type].slice(1).map(n=>btn(n+'　›',`toast('已选${n} · 下一步在世界中选址')`)).join('')}</div></div></div>`:
`<div class="box stack" style="height:329px;gap:15px"><div class="row between"><h3>由居民自动布置</h3>${btn(S.opts[0]?'已开启':'已关闭','dToggle(0)',S.opts[0])}</div><div class="row">${[['疏密','density',['稀疏','适中','丰富']],['风格','style',['拓荒木构','规整悬臂灯']],['每日上限','budget',[64,128,256,512].map(x=>x+' 格')]].map(([t,k,a])=>`<label>${t} <select onchange="rPanel('${k}',this.selectedIndex)">${a.map((x,i)=>`<option ${S[k]===i?'selected':''}>${x}</option>`).join('')}</select></label>`).join('')}</div>
<div><p class="label">允许布置的地方</p><div class="row" style="margin-top:7px">${['道路两旁','住宅附近','生产区域','公共空地'].map((n,i)=>btn((S.opts[i+1]?'✓ ':'')+n,`dToggle(${i+1})`,S.opts[i+1])).join('')}</div></div>
<div class="row between" style="border-top:1px solid #cdbd99;padding-top:14px"><div><b>当前区块</b><p class="muted">禁放会同时阻止自动修路，已有装饰物保留。</p></div>${btn(S.opts[5]?'已禁放 · 解除':'标为禁放区','dToggle(5)')}</div></div>`}</div>`
window.openFacility=i=>{S.tab=0;S.workplace=i;go('factory')}
const personNames=['Zara Hale','Lucian Dawn','Helen Moor']
function panelBody(i){
 const n=S.counts[i],max=[10,1,2][i],role=['矿工','伐木工','牧民'][i],q=S.tab
 if(q===1)return `<div class="stack"><div class="row between"><h3>${role} · ${n} / ${max} 人</h3><div class="row">${btn('−',`staff(-1)`)}${btn('＋',`staff(1)`)}</div></div><p class="muted">调整用工后由聚落调配，也可以指定某位居民。</p>
<div class="row" style="border-block:1px solid #d4c4a2;padding:12px 0">${art('person',48)}<div style="flex:1"><b>${personNames[i]}</b><p class="muted">${n?'已上岗':'待分配'}</p></div>${btn('查看人员名册',"showInfo('residents')")}</div><div class="row between"><span>从现有居民中挑选</span>${btn('安排工作',"go('job')",true)}</div></div>`
 if(q===2&&i===0)return `<div class="stack"><h3>井内仓库</h3><p>存储占用　0 / 200000</p><p class="muted">仓库里还没有物品。</p><div>${btn('存入背包物品',"toast('试存结束，未改变游戏背包')")}</div></div>`
 if(q===3)return `<div class="stack"><h3>建筑管理</h3><div class="row between"><span>建筑名称</span>${btn('修改名称',"renamePanel('facility')")}</div>${i===0?`<div class="row between"><span>建筑位置</span>${btn('查看位置',"showInfo('position')")}</div>`:''}<div class="row between" style="margin-top:20px;border-top:1px solid #d4c4a2;padding-top:15px"><span class="warn">拆除后将停用这座建筑</span>${btn('拆除…',"showInfo('demolish')")}</div></div>`
 if(i===0)return `<div class="row between"><h3>混合采掘</h3><b class="good">正在采矿</b></div><p style="margin:8px 0 18px" class="muted">矿工沿矿道开采，产物随岩层变化。</p><div class="row between"><b>矿道扩建</b><span>574 / 13,188 步</span></div><div style="margin:8px 0 15px;background:#ded2af;height:10px"><div style="height:100%;width:4.35%;background:#437458"></div></div><p>待封水　0 格　　已用圆石　0 块</p><div class="row between" style="margin-top:13px"><span class="warn">有 1 处待修，仍可采矿</span>${btn('查看位置',"showInfo('position')")}</div>`
 return `<div class="stack" style="gap:16px"><div class="row between"><h3>${i===1?'林木采伐':'养殖牲畜'}</h3><b class="good">正常运作</b></div>${i===1?'<p>伐木工在树场内采伐和补种树木。</p>':'<label>当前饲养　<select onchange="rPanel(\'selected\',this.selectedIndex)">'+['牛','羊','猪','鸡'].map((n,j)=>'<option '+(S.selected===j?'selected':'')+'>'+n+'</option>').join('')+'</select></label>'}
<div style="border-top:1px solid #d4c4a2;padding-top:16px" class="row between"><div><b>地面施工</b><p class="muted">${S.stop[i]?'已暂缓，进度保留':'按聚落安排修整地面'}</p></div>${btn(S.stop[i]?'继续施工':'暂缓施工','pauseGround()')}</div></div>`
}
window.pauseGround=()=>{const i=S.workplace;S.stop[i]=!S.stop[i];redraw()}
window.staff=delta=>{const i=S.workplace,n=S.counts[i]+delta;if(n<0||n>[10,1,2][i])return toast('已达到调配边界');S.counts[i]=n;redraw()}
views.factory=()=>{
 const i=S.workplace
 return `<div class="stack"><div class="row between"><div class="row">${['矿场','树场','牧场'].map((t,j)=>btn(t,`openFacility(${j})`,i===j)).join('')}</div><div class="row">${btn('砖瓦窑 ›',"go('kiln')")}${btn('教堂 ›',"go('church')")}</div></div>
 <div class="row" style="height:336px;align-items:stretch;gap:14px"><div class="box stack" style="width:203px;text-align:center;padding:10px;gap:8px"><div class="row" style="height:78px;justify-content:center">${art(['pick','tree','camp'][i],56)}<h3 style="max-width:108px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis">${safe(S.names[i])}</h3></div>${['生产进度','人员　'+S.counts[i]+' / '+[10,1,2][i],'库存','管理'].map((n,j)=>j===2&&i?'':btn(n,`rPanel('tab',${j})`,S.tab===j)).join('')}</div>
<div class="box" style="flex:1;padding:23px">${panelBody(i)}</div></div></div>`
}
})();
