(()=>{
const V=window.views;
const css=`<style>
#game .wp{height:386px;display:flex;flex-direction:column;gap:12px}
#game .wp .wpbody{display:grid;grid-template-columns:284px 1fr;gap:14px;flex:1}
#game .wp button:disabled{opacity:.52;cursor:default}
#game .wp button.danger{color:#913e27;border-color:#ad6044}
#game .wp .chosen{background:#d8e6cd;color:#24472f;border-color:#68885a;box-shadow:inset 4px 0 #417247}
#game .wp .wtab{height:40px;padding:0 20px;font-weight:600}
#game .wp .witem{display:flex;align-items:center;gap:14px;height:78px;text-align:left;width:100%;padding:0 15px}
#game .wp .witem strong{display:block;font-size:18px;margin-bottom:3px}
#game .wp small{font-size:14px}.wp .wpanel{display:flex;flex-direction:column;gap:14px}
#game .wp .wpanel{padding:20px}
.wp .wedge{background:#ecdfbc;padding:12px 14px;border-left:4px solid #a77a38;line-height:1.55}
#game .wp .wpanel h3{font-size:21px;margin:0}.wp .wflex{flex:1}.wp .wb{height:10px;background:#e1d4b6;margin-top:7px}.wp .wb i{display:block;height:100%;background:#51865a}
#game .wp .wgrid{display:grid;grid-template-columns:repeat(2,1fr);gap:7px}
.wp .wallcanvas{display:block;background:#b5c884;outline:2px solid #796540;outline-offset:-2px;cursor:crosshair}
.wp .wallcanvas text{font-family:"Microsoft YaHei",sans-serif;pointer-events:none}.wp .wlegend{font-size:15px;text-align:center}
#game .wp .we{display:grid;grid-template-columns:480px 1fr;gap:14px}
#game .wp .we button{padding:0 9px}
#game .wp .wtools{height:386px;display:flex;flex-direction:column;gap:11px}
#game .wp .wtools h3{margin:0;font-size:20px}
#game .wp .wtools .wedge{font-size:15px;padding:11px}
#game .wp .wfoot{height:66px;display:flex;gap:10px;align-items:center;justify-content:space-between}
</style>`;
const B=(name,call,cls='',disabled=false)=>`<button class="${cls}" onclick="pw.${call}" ${disabled?'disabled':''}>${name}</button>`;
const action=(s,f)=>B(s,f,'primary');
const Box=s=>css+'<div class="wp">'+s+'</div>';
let tab=0,i=0,prompt='',paused=true,cleared=[],settings=[true,true,0],dropped=new Set(),reviewed=false;
const jobs=[
 ['河湾木桥','桥面铺设','24 / 36 格','暂停后，已建桥面和材料都会保留。','撤销后不再继续，已建结构留在原地。'],
 ['住宅区整地','填平地基','18 / 30 格','两名工人正在填土。地基完工后，才能继续建住宅。','已填的土和挡土墙会保留。依赖这片地基的住宅可能停工。'],
 ['农田小路','铺设路面','9 / 15 格','这条自动路线连接农田和仓库。','保留已铺路面，以后不会自动重建这条路线。']
];
const clean=[
 ['清理植被','树木与花草','只清理地面以上 16 格内的植被。保留建筑、农田、道路和桥梁。','树木 3 棵、草 12 丛'],
 ['移除装饰物','整件移除','只拆完全落在选区内的装饰物，之后不在原位自动补回。','长椅 2 张、路灯 1 盏'],
 ['清理方块','保留地面','从较低角上方清至较高角以上 8 格。保留正式建筑和地面。','普通方块 21 格']
];
const auto=[
 ['自动修路','道路、台阶和通路','关闭后暂停公共道路工程。已确认建筑所需的地基仍会继续施工。'],
 ['住宅周边修整','平台和入户通道','关闭后暂停旧住宅周边修整。新建住房所需的地基仍然优先施工。'],
 ['用工安排','全聚落共用','按原岗位工作，空闲时修路和布置装饰物。']
];
const policy=['正常','秋收优先','紧急保供'];
const labels=['桥','土','路','草','饰','石','路','宅','工'];
const status=k=>tab===0?(dropped.has(k)?'已撤销':!k&&paused?'暂停中':'施工中'):tab===1?(cleared[k]?'已安排':clean[k][1]):k===2?policy[settings[2]]:settings[k]?'已开启':'已关闭';
V.works=()=>{
 const rows=[jobs,clean,auto][tab],r=rows[i],s=status(i),cancelled=dropped.has(i);
 const left=rows.map(([n],j)=>`<button class="witem ${j===i?'chosen':''}" onclick="pw.select(${tab},${j})"><span style="background:${['#946b3b','#627643','#637473'][j]};color:white;width:41px;height:41px;line-height:41px;text-align:center;font-weight:bold;font-size:20px">${labels[tab*3+j]}</span><span><strong>${n}</strong><small class="${!tab&&!j&&paused?'warn':'muted'}">${status(j)}${tab===0?' · '+rows[j][2]:''}</small></span></button>`).join('');
 let body='',buttons='';
 if(!tab){
 body=`<div><div class="row between"><span>${r[1]}</span><b>${r[2]}</b></div><div class="wb"><i style="width:${[66.67,60,60][i]}%"></i></div></div><div class="wedge">${cancelled||prompt?r[4]:!i&&paused?'上次由玩家暂停。继续后，居民会接着铺完余下的 12 格桥面。':r[3]}</div>`;
 if(!cancelled)buttons=prompt?B('返回','back()')+B('确认撤销','cancel()','danger'):B('撤销工程','ask()','danger')+(!i?action(paused?'继续修桥':'暂停修桥','pause()'):'');
 }else if(tab===1){
 body=`<div>${r[2]}</div><div class="wedge">${prompt||cleared[i]?'示例选区　12 × 8 格<br>'+r[3]:'先选地面两角，核对清单后再派工。'}</div>`;
 buttons=prompt?B('返回','back()')+action('确认清理','clean()'):action(cleared[i]?'另选区域':'框选区域','ask()');
 }else{
 body=`<div class="wedge">${i===2?[r[2],'最多调 2 名未锁定工人支援农田，暂停装饰布置。','优先搬运物资，暂停普通新建、维修、拆除和装饰布置。'][settings[2]]:r[2]}</div>`;
 if(i===1)body+=reviewed?'已提交重新勘察。':prompt?'<span class="warn">将重新规划整个聚落的住宅整地，停止旧计划未做的步骤。</span>':B('重新勘察全部住宅','ask()');
 buttons=prompt?B('返回','back()')+action('确认勘察','survey()'):i===2?policy.map((n,k)=>B(n,'policy('+k+')',k===settings[2]?'chosen':'')).join(''):action(settings[i]?'关闭此项':'开启此项','toggle()');
 }
 return Box(`<div class="row">${['工程进度','区域清理','自动安排'].map((n,k)=>B(n,'select('+k+',0)','wtab '+(tab===k?'primary':''))).join('')}<span class="wflex"></span>${B('城墙管理  ›',"open('segment')")}</div><div class="wpbody"><div class="stack">${left}<span class="wflex"></span><small class="muted">${['选中具体工程后再操作。','示例使用同一片空地演示。','设置对整个聚落生效。'][tab]}</small></div><div class="box wpanel"><div class="row between"><h3>${r[0]}</h3><b class="${!tab&&!i&&paused?'warn':'good'}">${s}</b></div>${body}<div class="wflex"></div><div class="row" style="justify-content:flex-end">${buttons}</div></div></div>`)
};
let d={p:[[4,12],[4,3],[16,3]],inside:1,h:0},undo=[],mode=0,moving=-1,check='',repair=false,remove=false,removed=false;
const line=(arr,c,w,dash='')=>`<polyline points="${arr.map(([x,y])=>[10+x*20,10+y*20].join(',')).join(' ')}" fill="none" stroke="${c}" stroke-width="${w}" stroke-linejoin="round" stroke-dasharray="${dash||'none'}"/>`;
const map=(seg=false)=>{
 let lines='',points='',trees='';
 for(const [x,y] of [[1,2],[2,4],[3,1],[2,12],[6,14],[7,13],[17,14],[15,12],[21,6],[22,3],[23,7],[10,2],[12,1],[15,7],[16,8],[1,8]])trees+=`<g transform="translate(${x*20} ${y*20})"><path fill="#76593c" d="M7 13h6v10H7z"/><path fill="#436141" d="M6 0h8v4h5v6h4v9H0v-9h3V4h3Z"/><path fill="#659355" d="M6 0h8v5h3v6H9v4H3V5h3Z"/></g>`;
 if(seg){
 lines=line([[4,12],[4,3],[18,3]],'#423f36',16)+line([[4,12],[4,3],[18,3]],'#998e74',12);
 if(!removed)lines+=line([[4,3],[4,12]],'#433222',18)+line([[4,3],[4,12]],remove?'#b44321':'#f9cb64',12);
 else lines=line([[4,3],[18,3]],'#423f36',16)+line([[4,3],[18,3]],'#998e74',12);
 points='<rect x="80" y="60" width="20" height="20" stroke="#234e4b" stroke-width="3" fill="#72e5d7"/>';
 if(!removed)points+='<rect x="60" y="151" width="60" height="27" fill="#4f3624"/><text x="90" y="170" fill="white" font-size="15" text-anchor="middle">西墙</text>';
 }else{
 lines=line(d.p,'#444336',16)+line(d.p,'#f9d07a',11)+line(d.p,'#b28a54',5,'2 7');
 d.p.forEach(([x,y],k)=>{
 if(k){let [a,b]=d.p[k-1];let ang=Math.atan2(y-b,x-a)*180/Math.PI+(d.inside===1?0:180);
 lines+=`<g transform="translate(${10+(x+a)*10} ${10+(y+b)*10}) rotate(${ang})"><path fill="#75f9ef" stroke="#143d37" stroke-width="2" d="M-4 9H4V20H11L0 32L-11 20H-4Z"/></g>`}
 points+=`<g transform="translate(${10+x*20} ${10+y*20})"><rect x="-12" y="-12" width="24" height="24" fill="${moving===k?'#bd5b2d':k===d.p.length-1?'#156445':'#443622'}" stroke="#fff0cf" stroke-width="2"/><text x="0" y="5" text-anchor="middle" fill="white" font-weight="bold" font-size="14">${k+1}</text></g>`
 })
 }
 return `<svg class="wallcanvas" viewBox="0 0 480 320" width="480" height="320" style="cursor:${seg?'default':'crosshair'}" ${seg?'':'onclick="pw.plot(event)"'} aria-label="城墙平面示意图">
 <defs><pattern id="wpGrid" width="20" height="20" patternUnits="userSpaceOnUse"><path d="M20 0H0V20" fill="none" stroke="#466135" opacity=".32"/></pattern></defs>
 <rect width="480" height="320" fill="#b8c886"/><path d="M0 0H180V40H120V140H80V240H140V320H0Z M280 120H480V320H320V240H340V180H280Z" fill="#a5b974"/>
 <path d="M390 0V100H410V200H390V280H370V320" fill="none" stroke="#e1c990" stroke-width="65"/><path d="M390 0V100H410V200H390V280H370V320" fill="none" stroke="#69a5b0" stroke-width="44"/>
 <path d="M210 320V210H260M210 200V160" stroke-width="28" stroke="#d7b679" fill="none"/>
 ${trees}<path d="M160 120h100v64H160Z" fill="#70482f"/><path d="M160 120h100v27H160Z" fill="#bd7644"/><path d="M158 147h104" stroke="#dca77b" stroke-width="7"/><rect x="200" y="171" width="20" height="13" fill="#503528"/><rect width="480" height="320" fill="url(#wpGrid)"/>
 <text x="210" y="164" text-anchor="middle" font-size="15" font-weight="bold" fill="white">营地</text>
 ${lines}${points}<rect x="432" y="10" width="36" height="32" fill="#203e30" opacity=".8"/><text x="450" y="32" fill="white" text-anchor="middle">北</text></svg>`
};
const remember=()=>undo.push(JSON.stringify(d));
const refresh=()=>{check='';moving=-1;redraw()};
const estimate=()=>d.p.slice(1).reduce((t,[x,y],j)=>t+Math.max(Math.abs(x-d.p[j][0]),Math.abs(y-d.p[j][1])),1);
V.wall=()=>{
 let total=estimate(),state=check==='quote',complete=check==='done',discard=check==='discard';
 let panel=check?`<h3>${state?'核对工程':complete?'已安排施工':'放弃这条墙线？'}</h3><span>石城墙 · ${d.p.length} 个墙点</span>
 ${discard?'未提交的墙点和调整将全部清除。':`<div class="wedge">示例用量 · 约 ${total} 格长<br>石砖　${total*6} 块<br>圆石　${total*3} 块</div><span class="muted">${state?'确认后从公共仓库扣料，居民到场施工。':'演示已结束，未写入游戏。'}</span>`}
 <div class="wflex"></div>${complete?action('再画一条','fresh()'):B('返回编辑','resume()')+(state?action('确认施工','order()'):B('放弃墙线','fresh()','danger'))}`:
 `<div class="row between"><h3>石城墙</h3><span>${d.p.length} / 32 点</span></div>
 <div class="wgrid">${['续画','移动点','删除点'].map((n,k)=>B(n,'tool('+k+')',mode===k?'primary':'')).join('')}${B('撤销','undo()','',!undo.length)}</div>
 <div class="row between"><span>墙基 ${d.h>0?'+':''}${d.h} 格</span>${B('−','shift(-1)','',d.h<=-2)}${B('＋','shift(1)','',d.h>=8)}</div>
 <div class="wgrid">${B('翻转内侧','flip()')}${B('换端续画','reverse()','',d.p.length<2)}</div>
 <div class="wedge">${moving>=0?'再点新位置，移动第 '+(moving+1)+' 点。':['点击地图加墙点。青色箭头指向城内。','选中编号，再点新位置。','点击编号移除墙点。'][mode]}</div>
 <div class="wflex"></div>${B('核对施工','quote()','primary',d.p.length<2)}`;
 return Box(`<div class="we"><div>${map()}<div class="wfoot"><span>墙线示意　·　绿色为续画端</span>${check?'':B('放弃草稿','discard()','danger',!d.p.length)}</div></div><div class="box wtools">${panel}</div></div>`)
};
V.segment=()=>Box(`<div class="we"><div>${map(true)}<div class="wfoot">青色交汇处由北墙共用，拆除时保留。${B('新画城墙',"open('wall')")}</div></div>
<div class="box wtools"><h3>${remove?'确认拆除西墙？':'营地西墙'}</h3><div class="muted">石城墙　·　10 格长</div><div class="wedge">${removed?'已安排拆除西墙。北墙保留。':remove?'红色段将拆除。与北墙交汇的部分保留。':repair?'维修已安排，等待居民到场。':'墙身有 2 处损坏。维修会消耗公共仓库的材料。'}</div>
 <div>相连墙段　北墙<br>交汇处　　1 处</div><div class="wflex"></div>
 ${removed?B('返回工程',"open('works')"):remove?B('返回','keep()')+B('确认拆除','remove()','danger'):B(repair?'已安排维修':'检查并维修','fix()','primary',repair)+B('拆除这段墙','askRemove()','danger')}</div></div>`);
window.pw={
 open:v=>go(v),select(t,j){tab=t;i=j;prompt='';redraw()},back(){prompt='';redraw()},ask(){prompt='yes';redraw()},cancel(){dropped.add(i);this.back()},clean(){cleared[i]=true;this.back()},pause(){paused=!paused;redraw()},toggle(){settings[i]=!settings[i];redraw()},policy(v){settings[2]=v;redraw()},survey(){reviewed=true;this.back()},
 tool(k){mode=k;refresh()},shift(n){remember();d.h=Math.max(-2,Math.min(8,d.h+n));refresh()},flip(){remember();d.inside*=-1;refresh()},reverse(){remember();d.p.reverse();d.inside*=-1;refresh()},undo(){if(undo.length)d=JSON.parse(undo.pop());refresh()},
 plot(e){if(check)return;let r=e.currentTarget.getBoundingClientRect(),x=Math.floor((e.clientX-r.left)*24/r.width),y=Math.floor((e.clientY-r.top)*16/r.height),idx=d.p.findIndex(([a,b])=>a===x&&b===y);
 if(mode===2||mode===1&&moving<0){if(idx<0)return toast('请点击有编号的墙点');if(mode===2){remember();d.p.splice(idx,1);refresh()}else{moving=idx;redraw()}return}
 if(idx>=0)return toast('这里已有墙点');if(x>=8&&x<=12&&y>=6&&y<=8)return toast('这里是营地，请绕开屋顶');if(mode===0&&d.p.length>=32)return toast('一条墙线最多 32 点');
 remember();if(mode===0)d.p.push([x,y]);else d.p[moving]=[x,y];refresh()},
 quote(){
  for(let k=1;k<d.p.length;k++){
   const [x,y]=d.p[k-1],[a,b]=d.p[k],len=Math.max(Math.abs(a-x),Math.abs(b-y));
   for(let j=1;j<len;j++){
    const u=Math.round(x+(a-x)*j/len),v=Math.round(y+(b-y)*j/len);
    if(u>=8&&u<=12&&v>=6&&v<=8)return toast('第 '+k+' 点至第 '+(k+1)+' 点穿过营地，请移动墙点。');
   }
  }
  check='quote';redraw()
 },resume(){refresh()},order(){check='done';redraw()},discard(){check='discard';redraw()},fresh(){d={p:[],inside:1,h:0};mode=0;undo=[];refresh()},
 fix(){repair=true;redraw()},askRemove(){remove=true;redraw()},keep(){remove=false;redraw()},remove(){removed=true;this.keep()}
}
})();
