(()=>{
// Direct reference to frames in the local test50 album. The page does not write to the game.
const shots='../界面图册_test50/images/'
window.openAlbum=id=>window.open('../界面图册_test50/index.html#'+id,'_blank','noopener')
const baseHome=views.home
views.home=()=>{
 let holder=document.createElement('div');holder.innerHTML=baseHome()
 const [pop,food]=[...holder.querySelectorAll('strong')].map(x=>x.textContent)
 const controls=holder.firstElementChild.lastElementChild, more=holder.querySelector('.homegrid')
 const work=`<div class="proj"><button onclick="openFacility(0)"><i></i><span>矿场</span><b class="warn">有 1 处待修</b><span>仍可采矿　›</span></button>
 <button onclick="go('works')"><i></i><span>营地旁的通路</span><b>正在整地</b><span>已完成 2 / 4 格　›</span></button></div>`
 return `<div class="topnav"><button class="primary" onclick="rPanel('more',false)">聚落总览</button><button onclick="openAlbum('B01')">职业分配</button><button onclick="openAlbum('C01')">建筑规划</button><button onclick="showInfo('stock')">仓库库存</button></div>
 <div class="homecards"><div>人口<strong>${pop}</strong><button class="textbtn" onclick="showInfo('residents')">居民名册　›</button></div><div>食物库存<strong>${food.split(' ')[0]}</strong>招募消耗 40<button class="textbtn" onclick="showInfo('stock')">查看库存　›</button></div></div>
 ${more?more.outerHTML:work+'<div class="homeLinks"><button class="textbtn" onclick="go(\'factory\')">生产建筑　›</button><button class="textbtn" onclick="go(\'camp\')">营地　›</button><button class="textbtn" onclick="go(\'works\')">公共工程　›</button></div>'}
 <div class="homeActions">${controls.firstElementChild.outerHTML}<button onclick="go('works')">聚落事务</button></div>
 <div class="homeBottom">${controls.lastElementChild.outerHTML}</div>`
}
const toolPreview=(gate)=>`<div class="construction">
 <div class="hudtitle">${gate?'独立石城门　·　朝北':'石城墙　·　平顶优先　　墙点 0 / 32'}</div>
 <div class="hudhint">${gate?'请移到空地上，避开屋顶。':'左键选择第一个墙点，青色箭头指向城内。'}</div>
 <div class="hudkeys">${gate?'R 旋转　　　左键选址　　　右键或 Esc 取消':'左键加点　　　退格撤销　　　R 翻转内侧　　　G 调整　　　Esc 取消'}</div>
 <div class="xp"></div></div>`
views.gate=()=>toolPreview(true)
views.wallhud=()=>toolPreview(false)
window.nativeDetails=(s,key)=>{
 const svg=s.querySelector('svg.wallcanvas')
 if(svg){
   const grid=svg.querySelector('[fill="url(#wpGrid)"]')
   while(grid.previousElementSibling.tagName.toLowerCase()!=='defs')grid.previousElementSibling.remove()
   const layer=document.createElementNS('http://www.w3.org/2000/svg','image')
   for(const [k,v] of Object.entries({href:shots+'H10-wallhud.png',x:-292,y:-94,width:1000,height:562.5}))layer.setAttribute(k,v)
   grid.before(layer)
   svg.querySelector('pattern path').setAttribute('stroke','#e0eed8')
   grid.insertAdjacentHTML('afterend','<rect x="160" y="120" width="100" height="60" fill="#1d1610" fill-opacity=".67" stroke="#f3daad" stroke-dasharray="4 3"/>')
   svg.querySelector('[x="210"]').setAttribute('y',155)
   for(const line of svg.querySelectorAll('[stroke="#f9d07a"]'))line.setAttribute('stroke','#65e7ff')
   for(const line of svg.querySelectorAll('[stroke="#b28a54"]'))line.setAttribute('stroke','#166674')
 }
 if(key==='kiln'||key==='church'){
   const names=['红砖块','陶瓦','玻璃','石头','平滑石头','石砖','泥坯','泥砖','泥巴']

   for(const label of s.querySelectorAll('.pn')){
     const i=names.indexOf(label.textContent)
     const tile=document.createElement('i')
     if(i>=0)tile.style.cssText=`background:url("${shots}E07-kiln.png") -${300+(i%2)*348}px -${189+46*Math.floor(i/2)}px`
     else {label.querySelector('svg')?.remove();continue}
     label.replaceChild(tile,label.firstElementChild)
   }
 }
}
})();
