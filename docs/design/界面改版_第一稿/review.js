(()=>{
const pages=[
['citizen','居民与工作','居民近况','B06-citizen','03','person','先看居民在做什么，再看需不需要帮忙','把日常活动、异常和个人资料分开。试着从近况查看工作安排，检查能否直接找到下一步。'],
['job','居民与工作','工作指派','B07-work','04','pick','给这位农民找一份有空缺的工作','试选猎人，核对工作地点和原岗位的变化。选定职业和建筑后再确认，保留自动调配的选择。'],
['home','聚落与建造','聚落总览','A01-home','01 · 02','camp','打开矿场，看看哪里需要处理','工程行优先显示进展或问题，坐标只在主动查询位置时出现。更多管理收起低频操作，玩家界面移除测试工具。'],
['decor','聚落与建造','装饰物','C11-objects','05','flower','手动选一件装饰物，或调整自动布置','建筑目录和设置统一使用“装饰物”。路灯、长椅和花坛按用途找，手动布置与自动设置分开。'],
['camp','聚落与建造','营地','D08-camp','07','camp','营地只保留能用的操作','统一使用“营地”，自定义名称照常保留。没有岗位的建筑不显示空的调配按钮。'],
['works','聚落与建造','公共工程','G01-town','06','path','从一项具体工程出发','查看施工任务和设置分开，先找到要处理的对象，再选择操作。对比原来的公共工程首页。'],
['factory','生产与库存','生产建筑','E04-mine','08','pick','切换矿场、树场和牧场，再看各自的人员页','把生产进度、人员和仓储分开。地面施工开关与人数各有位置。低频管理不占用日常作业区。'],
['kiln','生产与库存','砖瓦窑','E07-kiln','09','brick','一次设好常用建材的目标库存','试着批量设置，再单独改一项。生产目标按品种保留，缺料时轮到其他能做的建材。'],
['church','生产与库存','教堂','E11-brew','10','bottle','常用药水一起补，逐种决定储备量','普通、喷溅和滞留药水分别设置。库存不足才补货，具体分配规则见多品种生产方案。'],
['wall','城墙与城防','画墙与调整','H11-wall','11','wall','先看清走向、内外侧，再决定是否开工','在草图上试调墙线。这里演示操作方式，实际可施工范围仍须由游戏勘察。'],
['segment','城墙与城防','墙段管理','D13-wallsite','11','wall','找到要维修或拆除的那一段','已有墙段管理与新建画墙分开，重点看操作范围和相邻墙段的关系。']
]
const el=id=>document.getElementById(id), stage=el('stage'),frame=el('frame'),screen=el('screen')
let at=0,mode='draft',timer
const modeButtons=[...document.querySelectorAll('[data-mode]')]
document.querySelector('.logo').innerHTML=art('camp',34)
let section=''
pages.forEach(([id,g,name],i)=>{
 if(g!==section){section=g;el('nav').insertAdjacentHTML('beforeend','<h4>'+g+'</h4>')}
 const b=document.createElement('button')
 b.innerHTML='<span>'+String(i+1).padStart(2,'0')+'</span>'+name;b.dataset.view=id;b.onclick=()=>navigate(i);el('nav').append(b)
})
function scale(){
 if(frame.hidden)return
 let k=Math.min((frame.clientWidth-34)/800,(frame.clientHeight-34)/480,stage.classList.contains('full')?2.4:1.65)
 el('game').style.transform='scale('+Math.max(.1,k)+')'
}
new ResizeObserver(scale).observe(frame)
function setmode(m){
 mode=m;el('old').hidden=m==='draft';frame.hidden=m==='old';stage.classList.toggle('both',m==='both')
 for(const b of modeButtons){b.classList.toggle('active',b.dataset.mode===m);b.setAttribute('aria-pressed',b.dataset.mode===m)}
 scale()
}
modeButtons.forEach(b=>b.onclick=()=>setmode(b.dataset.mode))
window.toast=msg=>{const t=el('toast');t.textContent=msg;t.hidden=false;clearTimeout(timer);timer=setTimeout(()=>t.hidden=true,2550)}
window.redraw=()=>{screen.innerHTML=views[pages[at][0]]();scale()}
window.go=id=>{const i=pages.findIndex(x=>x[0]===id);if(i>=0)navigate(i)}
function navigate(i){
 at=i
 const [id,group,name,old,req,icon,action,why]=pages[i]
 document.querySelectorAll('#nav button').forEach(b=>b.classList.toggle('on',b.dataset.view===id))
 el('serial').textContent=group+'　/　反馈 '+req;document.querySelector('h1').textContent=name
 el('crest').innerHTML=art(icon,32)
 el('gameTitle').textContent=name
 el('context').textContent=['citizen','job'].includes(id)?'居民管理':'行旅营地'
 el('toast').hidden=el('closed').hidden=true
 const img=el('old').querySelector('img'),link=el('old').querySelector('a')
 img.src='../界面图册_test50/images/'+old+'.png';link.href=img.src;link.textContent='test50 · '+old.split('-')[0]+'　原图 ↗'
 el('try').textContent=action;el('why').textContent=why
 el('prev').disabled=i===0;el('next').disabled=i===pages.length-1
 el('progress').textContent=String(i+1).padStart(2,'0')+' / '+pages.length
 const b=document.querySelector('#nav .on'),nav=el('nav')
 if(innerWidth<=960)nav.scrollLeft+=b.getBoundingClientRect().left-16
 else if(b.getBoundingClientRect().top<nav.getBoundingClientRect().top||b.getBoundingClientRect().bottom>nav.getBoundingClientRect().bottom)nav.scrollTop+=b.getBoundingClientRect().top-nav.getBoundingClientRect().top-80
 try{history.replaceState(null,'','#'+id)}catch(e){}
 setmode(mode);redraw()
}
el('prev').onclick=()=>navigate(at-1);el('next').onclick=()=>navigate(at+1)
el('reset').onclick=()=>location.reload()
el('quit').onclick=()=>el('closed').hidden=false;el('closed').firstElementChild.onclick=()=>el('closed').hidden=true
function expand(){el('collapse').hidden=!stage.classList.toggle('full');scale()}
el('expand').onclick=el('collapse').onclick=expand
document.addEventListener('keydown',e=>{
 if(e.key==='Escape'&&stage.classList.contains('full'))expand()
 if(e.altKey||e.metaKey||e.ctrlKey||e.target.closest('input,select,textarea,[contenteditable]'))return
 if(e.key==='ArrowRight'&&at<pages.length-1)navigate(at+1)
 if(e.key==='ArrowLeft'&&at>0)navigate(at-1)
})
navigate(Math.max(0,pages.findIndex(x=>x[0]===location.hash.slice(1))))
})();
