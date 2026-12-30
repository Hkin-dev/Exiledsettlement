(()=>{
const colors=['白色','橙色','品红色','淡蓝色','黄色','黄绿色','粉红色','灰色','淡灰色','青色','紫色','蓝色','棕色','绿色','红色','黑色']
const dye='eee7da d07928 a44d99 5aabca d5ad32 77a831 c67988 555358 a19892 378682 813b9d 3e589c 7f502e 52783b a53828 333130'.split(' ')
const potions=['治疗','再生','抗火','夜视','水肺','力量','迅捷','跳跃','隐身','缓降','虚弱','伤害','剧毒','迟缓','神龟','蓄风','盘丝','渗浆','虫蚀']
const list=potions.concat(potions.filter((_,i)=>[1,2,3,4,5,6,7,8,9,10,12,13,14].includes(i)).map(n=>n+' · 延长'),potions.filter((_,i)=>[0,1,5,6,7,11,12,13,14].includes(i)).map(n=>n+' · 强化'))
const basic=['红砖块','陶瓦','玻璃','石头','平滑石头','石砖','泥坯','泥砖','泥巴']
function plan(ch){
 const goods=(ch?['普通','喷溅','滞留'].map((n,i)=>list.map(k=>(i?n:'')+k)):[basic,...['陶瓦','混凝土'].map(k=>colors.map(n=>n+k))]).flatMap((arr,c)=>arr.map((name,j)=>({name,c,j})))
 const samples=ch?[[12,6,3],[6,0,0,'缺恶魂之泪'],[6,6,0],[3,1,0],[3,0,0]]:[[128,84,2],[64,64,0],[96,0,0,'缺沙子'],[64,16,0],[32,32,0]]
 goods.forEach((g,i)=>{const [target,stock,busy,why]=samples[i]||[0,0,0];Object.assign(g,{i,target,saved:target,stock,busy,why})})
 return {ch,goods,tabs:ch?['普通药水','喷溅药水','滞留药水']:['基础建材','彩色陶瓦','混凝土'],tab:-1,page:0,batch:false,unit:ch?'瓶':'块',max:ch?192:4096,step:ch?3:8,def:ch?3:64}
}
const plans={church:plan(true),kiln:plan(false)}
let p
const live=()=>p.goods.filter(g=>g.target>0)
const scope=n=>p.goods.filter(g=>n===3||g.c===n)
const changes=()=>p.goods.filter(g=>g.saved!==g.target)
const draw=()=>window.redraw()
window.prodUI={
 tab(n){p.tab=n;p.page=0;draw()},
 page(n){p.page+=n;draw()},
 open(){p.batch=true;p.cat=Math.max(0,p.tab);p.qty=p.def;draw()},
 close(){p.batch=false;draw()},
 edit(i,el){
  const v=el.value,valid=/^\d+$/.test(v)&&+v<=p.max
  el.setCustomValidity(valid?'':'请填 0 至 '+p.max+' 的整数')
  if(!valid){el.reportValidity();return}
  if(i===-1)p.qty=+v;else p.goods[i].target=+v
  const box=el.closest('.pr')
  if(i===-1){
   const a=scope(p.cat),n=a.filter(g=>g.target!==p.qty).length
   box.querySelector('.prsum').textContent=a.length+' 种 · 合计目标 '+(a.length*p.qty)+' '+p.unit
   box.querySelector('.prcnt').textContent='将修改 '+n+' 项，包含已单独设置的品种。'
   box.querySelector('.foot .primary').disabled=n===0
  }else{
   const n=changes().length
   box.querySelectorAll('.foot .pb:last-child button').forEach(b=>b.disabled=n===0)
   box.querySelector('.foot small').textContent=n?'已改 '+n+' 项，保存后生效':'目标填 0 停补，已领料的批次会做完。'
  }
 },
 commit(i,el){
  this.edit(i,el)
  if(!el.checkValidity()){el.value=i===-1?p.qty:p.goods[i].target;el.setCustomValidity('');toast('请填 0 至 '+p.max+' 的整数');return}
  if(!el.closest('.pr').contains(document.activeElement) && !document.activeElement.matches('body')){draw();return}
  setTimeout(()=>{if(el.isConnected&&!el.closest('.pr').contains(document.activeElement))draw()},0)
 },
 set(i,v){
  if(!/^\d+$/.test(String(v))||+v>p.max){toast('请填 0 至 '+p.max+' 的整数');draw();return}
  if(i===-1)p.qty=+v;else p.goods[i].target=+v
  draw()
 },
 adjust(i,d){this.set(i,Math.max(0,Math.min(p.max,(i===-1?p.qty:p.goods[i].target)+d)))},
 batch(){scope(p.cat).forEach(g=>g.target=p.qty);p.batch=false;this.tab(p.cat===3?-1:p.cat)},
 reset(){p.goods.forEach(g=>g.target=g.saved);draw()},
 save(){const count=changes().length;p.goods.forEach(g=>g.saved=g.target);draw();toast('已在样稿中保留 '+count+' 项修改')}
}
const css=`<style>
#game .pr{display:grid;grid-template-rows:36px 36px 238px 46px;gap:10px;height:386px}
#game .pr small{font-size:14px}
#game .pr .box{padding:0;overflow:hidden}
#game .pr .pt{display:grid;grid-template-columns:219px 70px 70px 172px 131px 64px;align-items:center;height:41px;text-align:center;padding:0 12px}
#game .pr .pt:nth-child(odd){background:#eee1c4}
#game .pr .ph{background:#d4c199;height:31px;font-size:14px;color:#504029;font-weight:700}
#game .pr .pn{text-align:left;display:flex;gap:12px;align-items:center}
#game .pr .pm{display:flex;gap:4px;justify-content:center;align-items:center}
#game .pr .pm button,#game .pr .pt button{padding:0;height:30px;font-size:15px;min-width:30px}
#game .pr input{width:65px;height:30px;text-align:center;border:1px solid #b69b6f;background:#fffdf4;color:#3c3021;font-size:16px;font-weight:bold}
#game .pr .pb{display:flex;align-items:center;gap:10px}
#game .pr .foot{border-top:1px solid #bca478;padding-top:10px}
#game .pr .foot button{min-width:36px}
#game .pr .group{padding:18px 24px;display:flex;flex-direction:column;gap:15px;height:322px}
#game .pr .group strong{min-width:82px}
#game .pr .group .pb{min-height:37px}
#game .pr .group .pm button{width:34px}
</style>`
function icon(g){
 const col='#'+(p.ch?['b22e37','b44587','ef9225','4369ae','3496bf','843126','61a8bb','609553'][g.j%8]:g.c?dye[g.j]:['af5238','b88364','95c4cd','989595','acaeae','858684','a28251','926853','685950'][g.j])
 const path=p.ch?`<path d="M6 1h5v2h-1v3h2v1h1v2h1v4h-2v2H4v-2H2V9h1V7h1V6h2V3H5V1Z" fill="#526272"/><path fill="#d9e3de" d="M7 3h2v4h2v1h1v1h1v3h-1v1h-1v1H5v-1H4v-1H3V9h1V8h1V7h2Z"/><path fill="${col}" d="M4 9h8v3h-1v1H5v-1H4z"/><path fill="#fff" d="M5 9h2v2H5z"/><path fill="#a46634" d="M6 1h4v2H6z"/>`:`<path fill="${col}" d="M0 4 8 0l8 4v8l-8 4-8-4z"/><path fill="#ffffff44" d="M0 4 8 0l8 4-8 4z"/><path fill="#2c14004d" d="M8 8l8-4v8l-8 4z"/>${g.c===0&&[0,5,7].includes(g.j)?'<path stroke="#fae5c386" d="M0 8l8 4 8-4M3 6v4M6 11v4M11 7v4M14 9v4"/>':''}`
 return `<svg width="26" height="26" viewBox="0 0 16 16" shape-rendering="crispEdges">${path}</svg>`
}
function btn(t,action,primary=false,off=false){return `<button ${off?'disabled':''} class="${primary?'primary':''}" onclick="prodUI.${action}">${t}</button>`}
function input(i,n,title){return `<div class="pm">${btn('−',`adjust(${i},-${p.step})`,false,!n)}<input aria-label="${title}目标" inputmode="numeric" value="${n}" maxlength="4" onfocus="this.select()" onkeydown="if(event.key==='Enter')this.blur()" oninput="prodUI.edit(${i},this)" onchange="prodUI.commit(${i},this)">${btn('+',`adjust(${i},${p.step})`,false,n===p.max)}</div>`}
function row(g){
 const gap=g.target-g.stock-g.busy
 const status=!g.target?(g.busy?'完成本批后停':'未启用'):g.busy?(p.ch?'酿造中':'制作中'):gap<=0?'已备足':g.why||'等待补货'
 return `<div class="pt"><b class="pn">${icon(g)}${g.name}</b><span>${g.stock}</span><span>${g.busy||'—'}</span>${input(g.i,g.target,g.name)}<span class="${!g.target?'muted':g.why&&gap>0?'warn':gap<=0||g.busy?'good':''}">${status}</span>${btn(g.target?'停补':'启用',`set(${g.i},${g.target?0:g.saved||p.def})`)}</div>`
}
function show(id){
 p=plans[id]
 const a=live(),rows=p.tab<0?a:scope(p.tab),pages=Math.max(1,Math.ceil(rows.length/5)),dirty=changes().length
 p.page=Math.max(0,Math.min(p.page,pages-1))
 const top=`<div class="row between"><span><b>聚落共用</b>　已启用 ${a.length} / ${p.goods.length} 种</span><span class="muted">库存不足就补，缺料先做其他品种。</span></div>`
 if(p.batch){
 const set=scope(p.cat),cnt=set.filter(g=>g.target!==p.qty).length
 return css+`<div class="pr" style="grid-template-rows:36px auto">${top}<div class="group box"><h3>批量设置库存目标</h3><div class="pb"><strong>选择范围</strong>${p.tabs.concat('全部品种').map((t,i)=>btn(t,'cat('+i+')',i===p.cat)).join('')}</div><div class="pb"><strong>每种保留</strong>${input(-1,p.qty,'每种')} ${p.unit}　<small class="muted">填 0 停止补货，最多 ${p.max} ${p.unit}</small></div><div><b class="good prsum">${set.length} 种 · 合计目标 ${set.length*p.qty} ${p.unit}</b>　<span class="prcnt">将修改 ${cnt} 项，包含已单独设置的品种。</span><p class="muted">只补不足的数量。降低目标不销毁库存，已领料的批次继续做完。</p></div><div class="row between foot" style="margin-top:auto"><small>返回清单后可逐项微调，再统一保存。</small><div class="pb">${btn('取消','close()')}${btn('填入清单','batch()',true,!cnt)}</div></div></div></div>`
 }
 return css+`<div class="pr">${top}<div class="row between"><div class="pb">${['补货清单',...p.tabs].map((t,i)=>btn(t,`tab(${i-1})`,p.tab===i-1)).join('')}</div>${btn('批量设置','open()')}</div><div class="box"><div class="pt ph"><span style="text-align:left">${p.ch?'药水':'建材'}</span><span>在仓</span><span>在制</span><span>目标（${p.unit}）</span><span>状态</span><span>操作</span></div>${rows.slice(p.page*5,p.page*5+5).map(row).join('')||'<div style="text-align:center;padding:65px 0"><h3>暂未安排补货</h3>按分类启用单品，或点“批量设置”一起添加。</div>'}</div><div class="row between foot"><div class="pb">${btn('‹','page(-1)',false,p.page===0)}${p.page+1} / ${pages}${btn('›','page(1)',false,p.page+1>=pages)}</div><small class="muted">${dirty?'已改 '+dirty+' 项，保存后生效':'目标填 0 停补，已领料的批次会做完。'}</small><div class="pb">${btn('撤销修改','reset()',false,!dirty)}${btn('保存目标','save()',true,!dirty)}</div></div></div>`
}
window.prodUI.cat=n=>{p.cat=n;draw()}
window.views.kiln=()=>show('kiln')
window.views.church=()=>show('church')
})()
