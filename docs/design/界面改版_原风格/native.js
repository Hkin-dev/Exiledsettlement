(()=>{
const pages=[
 ['citizen','居民近况','B06-citizen','示例数据。查看当前工作、体温和职业经验。可点「安排工作」给 Perry 换岗。'],
 ['job','工作指派','B07-work','先选工作地点，确认后才固定。可指定名额包含自动派工人员的岗位。'],
 ['bag','随身物品','B09-bag','沿用居民原有模型、装备与背包格。此处直接展示原背包截图。'],
 ['home','聚落总览','A01-home','点「更多管理」或矿场一行。坐标移到建筑详情的「查看位置」。'],
 ['decor','装饰物','C11-objects','按用途找装饰物，切换「自动布置」查看居民的布置范围。'],
 ['camp','营地','D08-camp','营地保留已有名称，默认名称缩短，取消无岗位提示。'],
 ['works','公共工程','G01-town','选中具体工程后再继续或撤销。区域清理和自动安排单独操作。'],
 ['factory','生产建筑','E04-mine','矿场、树场、牧场的生产、人员和管理分开。低频操作收进管理。'],
 ['kiln','砖瓦窑','E07-kiln','点「批量设置」，给多种建材设目标，再单独调整和保存。'],
 ['church','教堂','E11-brew','各类药水共用一张补货清单。数量为 0 时停补，已领料的批次做完。'],
 ['wallhud','画墙提示','H10-wallhud','静态示意。操作提示与经验条分开。切到 H11 可试画墙。'],
 ['gate','城门选址','H14-gatehud','静态示意。此处模拟屋顶挡住城门，实际选址要由游戏勘察。'],
 ['wall','画墙与调整','H11-wall','实景底图仅作示意。点图添加墙点，调整内侧和墙基，核对后再下单。'],
 ['segment','墙段管理','D13-wallsite','点「拆除这段墙」查看交汇处会留下哪些部分。']
]
const $=id=>document.getElementById(id)
const rawCitizen=views.citizen,rawJob=views.job
let thermal=false,old=false,at=0,timer
const extract=fn=>{const t=document.createElement('div');t.innerHTML=fn();return t}
const tabs=i=>`<div class="tabs">${['近况','工作','随身物品'].map((n,j)=>`<button class="${i===j?'primary':''}" onclick="go('${pages[j][0]}')">${n}</button>`).join('')}</div>`
const meter=(n,col)=>`<div class="meter"><i style="width:${n}%;background:${col}"></i></div>`
window.bodyTemp=()=>{thermal=!thermal;redraw()}
views.citizen=()=>{
 const src=extract(rawCitizen),role=src.querySelector('.rc-card .good').textContent.split(' · '),locked=src.querySelector('.rc-task .muted').textContent.includes('固定'),farmer=role[0]==='农民',waiting=src.querySelector('.rc-task h3').textContent
 return tabs(0)+`<div class="overview">
 <div class="leftWho"><div class="playerpic" role="img" aria-label="Perry 的原版游戏模型截图"></div>
 <span style="font-size:20px">${role[0]}</span><span>${role[1]}</span>
 <span class="good">${locked?'岗位已固定':'聚落自动分配'}</span>
 <button class="textbtn" onclick="go('bag')">随身物品　2 格　›</button></div>
 <div class="whoStats">
 <div class="task"><div style="font-size:18px">${waiting}</div><div class="muted">${locked?'工作已固定。要让聚落重新安排，可解除指派。':'有任务时会自动去做，无需手动指派。'}</div></div>
 <div class="row between" style="margin-top:21px"><div style="width:46%">生命　　　20 / 20${meter(100,'#b25037')}</div><div style="width:46%">饱食　　　85 / 100${meter(85,'#c17f2a')}</div></div>
 <div class="band"><span class="good">${thermal?'体温 36.9℃　气温 13.9℃　湿润 0%':'体温正常　·　未穿保暖衣物'}</span><button class="textbtn" onclick="bodyTemp()">${thermal?'收起':'体温详情'}　›</button></div>
 <div class="mcRule"></div><div class="row between"><span>${role[0]}　${farmer?1:0} 级</span><span>经验　${farmer?'15 / 25':'0 / 10'}</span></div>
 ${meter(farmer?60:0,'#588540')}<p class="muted" style="margin-top:8px">${farmer?'农活效率提高 12.5%，还差 10 点经验升级。':'换工作会保留之前的职业经验。'}</p>
 <div class="mcAction"><span class="muted">${locked?'可恢复自动分配':''}</span><button onclick="go('job')">安排工作</button></div></div></div>`
}
views.bag=()=>tabs(2)+'<div class="nativebag" aria-label="原版背包截图"></div>'
views.job=()=>tabs(1)+rawJob().replace('Perry Ashford　·　','当前　').replace('岗位固定，不再自动调配。','确认后固定岗位，聚落不再自动改派。')
const raw={...views}
const nativeImages={home:'A01-home',more:'A02-more',tree:'E02-trees',pasture:'E03-pasture',mineStaff:'E05-minestaff',decor:'G08-decor'}
function updatePicture(){
 const s=$('screen'),key=pages[at][0]
 let oldKey=pages[at][2]
 if(key==='home'&&s.textContent.includes('收起管理'))oldKey=nativeImages.more
 if(key==='factory'){
 const b=s.querySelector('button.primary')?.textContent
 if(b==='树场')oldKey=nativeImages.tree
 else if(b==='牧场')oldKey=nativeImages.pasture
 else if(s.textContent.includes('查看人员名册'))oldKey=nativeImages.mineStaff
 }
 if(key==='decor'&&s.textContent.includes('由居民自动布置'))oldKey=nativeImages.decor
 $('original').src='../界面图册_test50/images/'+oldKey+'.png'
}
window.redraw=()=>{
 const key=pages[at][0],s=$('screen')
 s.innerHTML=raw[key]()
 if(['decor','factory','home'].includes(key)){
 const top=s.querySelector('.stack>.row')
 if(key!=='home')top?.classList.add('stabs')
 if(key==='factory')s.querySelector('.box.stack')?.classList.add('stabs')
 }
 if(['camp','home','factory','decor'].includes(key)){
 for(const svg of s.querySelectorAll('svg')){
 const p=svg.parentNode
 if(key==='camp'||key==='decor'){svg.remove();continue}
 const txt=p.textContent
 if(key==='factory'){svg.remove();continue}
 const src=txt.includes('矿场')?'mine':txt.includes('通路')?'path':null
 if(!src){svg.remove();continue}
 const span=document.createElement('span');span.className='tiny '+src;svg.replaceWith(span)
 }
 }
 nativeDetails(s,key);updatePicture()
}
window.toast=m=>{const t=$('toast');t.textContent=m;t.hidden=false;clearTimeout(timer);timer=setTimeout(()=>t.hidden=true,2500)}
function resize(){
 const w=$('stage').clientWidth,h=$('stage').clientHeight
 let sc=Math.min(w/1280,h/720)
 if(w<990&&(at<3||!old&&!['gate','wallhud','home'].includes(pages[at][0])))sc=Math.min((w-16)/800,(h-16)/524)
 if(sc>=1&&sc<1.3)sc=1
 $('world').style.transform='scale('+sc+')'
}
function showOld(on){old=on;$('world').classList.toggle('show',on);$('old').textContent=on?'看改版':'看原图';resize()}
function openAt(i){
 if(i<0||i>=pages.length)return
 at=i;const [id,title,img,hint]=pages[i]
 $('pages').value=id;$('prev').disabled=i===0;$('next').disabled=i===pages.length-1
 $('hint').textContent='交互样稿　·　'+hint;$('gameTitle').textContent=i<3?'Perry Ashford':title
 $('gameTitle').className=i<3?'residentName':''
 $('world').classList.toggle('resident',i<3)
 $('world').dataset.id=id
 $('toast').hidden=$('reopen').hidden=true;$('game').hidden=false
 try{history.replaceState(null,'','#'+id)}catch(e){}
 redraw();resize()
}
window.go=id=>openAt(pages.findIndex(p=>p[0]===id))
pages.forEach(([id,name,shot],i)=>$('pages').add(new Option(shot.split('-')[0]+'　'+name,id)))
$('pages').onchange=e=>go(e.target.value)
$('prev').onclick=()=>openAt(at-1);$('next').onclick=()=>openAt(at+1)
$('old').onclick=()=>showOld(!old)
$('reset').onclick=()=>location.reload()
$('quit').onclick=()=>{$('game').hidden=true;$('reopen').hidden=false}
$('reopen').onclick=()=>openAt(at)
$('full').onclick=()=>{document.body.classList.toggle('max');resize();if(document.body.classList.contains('max'))toast('按 Esc 或双击背景退出全屏')}
$('stage').ondblclick=e=>{if(document.body.classList.contains('max')&&!e.target.closest('#game'))$('full').click()}
window.onresize=resize
window.addEventListener('hashchange',()=>go(location.hash.slice(1)))
document.addEventListener('keydown',e=>{
 if(e.key==='Escape'&&document.body.classList.contains('max'))$('full').click()
 if(e.target.closest('input,textarea'))return
 if(e.target.closest('select')&&e.key!=='v')return
 if(e.key==='ArrowLeft')openAt(at-1)
 if(e.key==='ArrowRight')openAt(at+1)
 if(e.key.toLowerCase()==='v')showOld(!old)
})
openAt(Math.max(0,pages.findIndex(x=>x[0]===location.hash.slice(1))))
})();
