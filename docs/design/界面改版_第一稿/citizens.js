/* Offline review only. No server or save data. */
(() => {
const jobs = [
 ['农民','南田',1,0,'播种、照料作物，把收成交到仓库。'],
 ['猎人','林边狩猎小屋',2,0,'外出狩猎，把猎物带回聚落。'],
 ['农民','东田',1,0,'照料东田的作物，把收成交到仓库。'],
 ['矿工','河岸矿场',10,1,'下井采矿，继续扩建矿道。'],
 ['工人','不固定地点',0,0,'参与施工和搬运，具体任务由聚落安排。'],
 ['伐木工','松林树场',1,1,'已有一名居民固定在这里。'],
 ['牧民','山坡牧场',2,0,'牧场尚未启用。',true],
 ...['工匠 工匠坊','渔夫 渔屋','木匠 锯木厂','仓库管理员 仓库','瓜农 瓜田','游商 市场','厨师 酒馆或餐厅','窑工 砖瓦窑','教师 学校','牧师 教堂'].map(s=>{let [j,b]=s.split(' ');return [j,b,0,0,'需要先建好并启用'+b+'。',true]})
];
let current=0,locked=false,selected=1,bag=false,detail=false,all=false,page=0,changed=false;
const here=()=>jobs[current], label=i=>jobs[i][0]+' · '+jobs[i][1];
const refresh=()=>window.redraw(), maxRows=5;
const pickable=i=>!jobs[i][5]&&(!jobs[i][2]||jobs[i][2]>jobs[i][3]);
const list=()=>jobs.map((_,i)=>i).filter(i=>all||pickable(i)).sort((a,b)=>(a===current?-1:b===current?1:0));
const rank=i=>jobs[i][0]==='农民'?'农民 1 级':'新手'+jobs[i][0];
window.residentUI={
 bag(){bag=!bag;refresh()},detail(){detail=!detail;refresh()},
 change(){bag=false;detail=false;go('job')},
 back(){go('citizen')},
 pick(i){selected=i;refresh()},
 tab(v){all=v;page=0;if(!list().includes(selected))selected=current;refresh()},
 flip(v){page+=v;selected=list()[page*maxRows];refresh()},
 release(){locked=false;refresh();toast('已恢复自动分配。聚落可以重新安排工作。')},
 apply(){if(!pickable(selected))return;changed ||=current!==selected;current=selected;locked=true;page=0;bag=false;detail=false;go('citizen');toast('已固定岗位 · '+label(current))}
};
const ui=(call,txt,cl='',disabled=false)=>'<button class="'+cl+'" '+(disabled?'disabled':'')+' onclick="residentUI.'+call+'">'+txt+'</button>';
const css=`<style>
#game .rj .rj-list .rj-filter button{min-width:0}
#game .rc{height:386px;display:grid;grid-template-columns:220px 1fr;gap:14px}
#game .rc .rc-card{padding:0;overflow:hidden;text-align:center;background:#f9efd6}
#game .rc .rc-card h3{margin:13px 0 2px;font-size:21px}
#game .rc .rc-pic{display:block;width:100%;height:221px;background:#b4d6cc;border-bottom:2px solid #766348}
#game .rc .rc-card button{width:184px;margin-top:14px}
#game .rc .rc-main{display:grid;grid-template-rows:148px 116px 98px;gap:12px}
#game .rc .rc-task{border-left:5px solid #40744d;padding:13px 16px;display:flex;flex-direction:column;justify-content:space-between}
#game .rc .rc-task h3{font-size:22px;line-height:1.3}
#game .rc .rc-line,#game .rj .rc-line{display:flex;align-items:center;justify-content:space-between;gap:8px}
#game .rc .rc-vitals{display:grid;grid-template-columns:1fr 1fr;gap:12px 20px;padding:14px 16px}
#game .rc .rc-vitals .rc-line:last-child{grid-column:span 2;border-top:1px solid #cfc5a8;padding-top:7px}
#game .rc .rc-bar{height:10px;background:#e0d6b9;margin-top:8px;box-shadow:inset 0 2px #0001}
#game .rc .rc-bar i{display:block;height:100%;border-top:2px solid #ffffff33}
#game .rc .rc-exp{padding:12px 16px}
#game .rc .rc-exp .rc-bar{height:7px;margin:7px 0}
#game .rc .rc-slot{display:flex;align-items:center;justify-content:space-between;border-bottom:1px solid #d8cbaa;padding:11px 0}
#game .rc .rc-slot:last-child{border:0}
#game .rc .rc-bag{height:386px;padding:16px}
#game .rc .rc-items{display:grid;grid-template-columns:repeat(9,1fr);gap:3px;margin-top:14px}
#game .rc .rc-items span{height:37px;background:#e0d6bc;box-shadow:inset 2px 2px #c7b895,inset -2px -2px #f4ebd6;display:grid;place-items:center}
#game .rj{display:grid;grid-template-rows:56px 318px;gap:12px;height:386px}
#game .rj .rj-current{padding:8px 13px}
#game .rj .rj-panes{display:grid;grid-template-columns:404px 334px;gap:14px}
#game .rj .rj-list{padding:10px 12px;display:grid;grid-template-rows:35px 1fr 28px;gap:6px}
#game .rj .rj-filter button{flex:1;height:32px;font-size:15px}
#game .rj .rj-page button{height:28px;padding:0 11px}
#game .rj .rj-list button.rj-place{display:grid;width:100%;align-items:center;text-align:left;grid-template-columns:97px 1fr auto;border:1px solid transparent;border-bottom-color:#d9cbae;padding:0 8px;height:43px;background:transparent;box-shadow:none;font-size:16px}
#game .rj .rj-list button.rj-place:hover{background:#ede5ca}
#game .rj .rj-list button.rj-select{border-color:#5a8167;background:#dce9d7;color:#254e38;box-shadow:inset 4px 0 #42684f}
#game .rj .rj-preview{display:flex;flex-direction:column;gap:10px;padding:16px}
#game .rj .rj-preview h3{font-size:21px}
#game .rj .rj-notice{border-top:1px solid #d7c9a9;padding-top:9px;min-height:63px}
#game .rj .rj-preview button{width:100%;margin-top:auto}
#game .rc small,#game .rj small{font-size:14px}
</style>`;
// Original pixel portrait. The scenery and resident share a 44-unit pixel grid.
const portrait=`<svg class="rc-pic" viewBox="0 0 44 44" shape-rendering="crispEdges" aria-label="Perry 的人物预览" role="img">
<path fill="#fbe6a4" d="M33 4h6v6h-6z"/><path fill="#edf1de" d="M0 8h4V6h6v2h4v2H0zm29 5h4v-2h6v2h5v2H29z"/>
<path fill="#86ad96" d="M0 20h5v-3h5v2h4v3h12v-2h5v-2h5v-3h8v18H0z"/>
<path fill="#567e60" d="M0 16h4v3h3v5h2v4h24v-4h4v-5h4v-2h3v17H0z"/>
<path fill="#94ad5b" d="M0 29h44v15H0z"/><path fill="#6f9046" d="M0 36h44v8H0z"/><path fill="#dbb268" d="M0 32h19v4H0zm28-1h16v4H28z"/>
<path fill="#58733f" d="M1 38h5v1H1zm36 1h4v1h-4zM10 40h24v2H10z"/>
<path fill="#443029" d="M14 6h3V4h11v2h2v11H14z"/>
<path fill="#6f4831" d="M14 7h3V5h8v1h2v2h-8v2h-5z"/>
<path fill="#df9d6a" d="M16 11h8V9h4v8h-2v2h-8v-2h-2z"/><path fill="#b76c47" d="M16 11h2v6h2v1h-2v-1h-2zm5 4h3v1h-3z"/>
<path fill="#342e2a" d="M19 12h2v2h-2zm6 0h2v2h-2z"/>
<path fill="#915022" d="M12 19h6v-1h8v1h6v9H12z"/><path fill="#cd833b" d="M12 19h4v7h-4zm16 0h4v7h-4zm-11 0h10v11H17z"/>
<path fill="#f1d69d" d="M20 19h4v3h-4zm-8 8h4v1h-4zm16 0h4v1h-4z"/>
<path fill="#c58252" d="M12 28h4v4h-4zm16 0h4v4h-4z"/>
<path fill="#354753" d="M17 19h2v5h6v-5h2v20H17z"/><path fill="#526775" d="M18 25h7v5h-7zm0 7h3v5h-3zm5 0h3v5h-3z"/>
<path fill="#e0b760" d="M18 24h1v1h-1zm7 0h1v1h-1z"/><path fill="#392e29" d="M16 37h5v3h-5zm7 0h5v3h-5z"/>
</svg>`;
const bar=(percent,color)=>`<div class="rc-bar"><i style="width:${percent}%;background:${color}"></i></div>`;
const inventory=()=>`<div class="box rc-bag"><div class="rc-line"><h3>随身物品</h3><span class="muted">占用 2 / 36 格</span></div>
<div class="rc-items">${Array.from({length:36},(_,i)=>'<span title="'+(i===0?'胡萝卜 × 6':i===1?'苹果 × 1':'空格')+'">'+(i===0?'<svg width="29" height="29" viewBox="0 0 16 16"><path fill="#448444" d="M8 5V1h2v3l3-3h2v2l-3 3h3v2h-5z"/><path fill="#db701b" d="M1 15l4-11h4l3 4-1 3z"/><path fill="#ffa126" d="M3 13l3-8h2l2 2z"/></svg>':i===1?'<svg width="27" height="27" viewBox="0 0 16 16"><path fill="#765331" d="M7 6V1h2v5z"/><path fill="#4d8a3f" d="M9 4V2h5v2z"/><path fill="#b94a30" d="M2 6h2V5h8v1h2v6h-2v3H4v-3H2z"/><path fill="#ec874e" d="M4 7h3v2H4z"/></svg>':'')+'</span>').join('')}</div>
<div class="rc-slot"><b>胡萝卜 × 6　苹果 × 1</b><small class="muted">只读</small></div><div class="rc-slot"><b>双手</b>没有手持物品</div><div class="rc-slot"><b>护甲</b>未穿戴</div></div>`;
window.views.citizen=()=>css+`<div class="rc">
<div class="box rc-card">${portrait}<h3>Perry Ashford</h3><div class="good">${label(current)}</div>${ui('bag()',bag?'返回近况':'随身物品 · 2 格')}</div>
${bag?inventory():`<div class="rc-main">
<div class="box rc-task"><div class="rc-line"><span class="label">现在在做什么</span><span class="muted">${locked?'岗位已固定':'聚落自动分配'}</span></div>
<h3>${changed?'等待下一项工作':'在营地等候派工'}</h3>
<div class="rc-line"><span>${locked?'岗位已固定，不会自动改派。':'有活时会自动去做，无需指派。'}</span>${ui('change()','安排工作 →','primary')}</div></div>
<div class="box rc-vitals"><div><div class="rc-line"><b>生命</b>20 / 20</div>${bar(100,'#b9553e')}</div><div><div class="rc-line"><b>饱食</b>85 / 100</div>${bar(85,'#cd8b31')}</div>
<div class="rc-line"><span>${detail?'体温 36.9 ℃　气温 13.9 ℃　干燥':'<b class="good">体温正常</b>　未穿保暖衣物'}</span>${ui('detail()',detail?'收起':'体温详情')}</div></div>
<div class="box rc-exp"><div class="rc-line"><b>${rank(current)}</b><span>升级经验　${here()[0]==='农民'?'15 / 25':'0 / 10'}</span></div>${bar(here()[0]==='农民'?60:0,'#608758')}
<span class="muted">${here()[0]==='农民'?'农活效率提高 12.5%，再获 10 点经验升到 2 级。':'该职业单独积累经验，换工作会保留原职业经验。'}</span></div>
</div>`}</div>`;
window.views.job=()=>{
 const [job,place,cap,used,desc,inactive]=jobs[selected],same=current===selected,can=pickable(selected)&&!(same&&locked),items=list(),total=Math.ceil(items.length/maxRows);
 const state=i=>{const [j,n,c,u,d,off]=jobs[i];return i===current?'当前':off?c?'未启用':'缺建筑':!c?'不限人数':c===u?'已满':'可指定 '+(c-u)+' 人'};
 return css+`<div class="rj">
 <div class="box rc-line rj-current"><b>Perry Ashford　·　${label(current)}</b><div class="row">${locked?ui('release()','恢复自动分配'):'<span class="muted">聚落自动分配</span>'}${ui('back()','返回近况')}</div></div>
 <div class="rj-panes"><div class="box rj-list"><div class="row rj-filter">${ui('tab(false)','可指派',all?'':'primary')}${ui('tab(true)','全部岗位',all?'primary':'')}</div>
 <div>${items.slice(page*maxRows,page*maxRows+maxRows).map(i=>ui('pick('+i+')','<b>'+jobs[i][0]+'</b><span>'+jobs[i][1]+'</span><small class="'+(pickable(i)?'good':'muted')+'">'+state(i)+'</small>','rj-place '+(i===selected?'rj-select':''))).join('')}</div>
 <div class="rc-line rj-page">${total>1?ui('flip(-1)','前一页','',!page)+'<span>'+(page+1)+' / '+total+'</span>'+ui('flip(1)','后一页','',page>=total-1):'<small class="muted">可指定人数包含自动分配的岗位。</small>'}</div></div>
 <div class="box rj-preview"><span class="label">${same?'当前岗位':'准备指派'}</span><h3>${job} · ${place}</h3>
 <span>${desc}</span>
 <div class="muted">${cap?'固定人员 '+(used+Number(same&&locked))+' / '+cap+' 人':inactive?'暂无岗位':'无需指定地点'}　${rank(selected)}</div>
 <div class="rj-notice">${!pickable(selected)?'<span class="warn">'+(inactive?'启用后才可指派。':'需先解除一人的固定指派。')+'</span>':same?(locked?'已固定。恢复自动分配后，聚落可重新调配。':'岗位固定，不再自动调配。'):'离开'+(here()[2]?here()[1]:'普通工人岗位')+'。岗位固定，不再自动调配。'}</div>
 ${ui('apply()',can?same?'固定当前岗位':'指派并固定为'+job:locked&&same?'已固定':'暂不可指派','primary',!can)}</div></div></div>`;
};
})();
