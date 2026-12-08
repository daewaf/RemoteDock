const pc = !window.DockAndroid;
const handset = !pc && !window.DockAndroid.fixedFullscreen();
document.body.classList.toggle('handset', handset);
if (window.DockAndroid?.fixedFullscreen?.()) {
 document.querySelector('meta[name="viewport"]').content =
   'width=device-width,initial-scale=1,minimum-scale=1,maximum-scale=1,user-scalable=no';
 document.documentElement.style.touchAction = 'pan-x pan-y';
}
const safe = value => String(value ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
let data = {}, current = 0, history = [];
const native = action => pc ? window.chrome?.webview?.postMessage(action) : DockAndroid.act(action);
const value = key => safe(data[key] || '—');
const deviceRows = () => (data.devices || []).map(d => '<div class="usbrow"><span class="icoBox">'+ic('usb')+'</span><div class="rowtext"><b>'+safe(d.name)+'</b><small>'+safe(d.id)+'</small></div><span class="tag push">'+safe(d.port)+'</span></div>').join('') || '<div class="usbrow"><span class="icoBox">'+ic('usb')+'</span><div class="rowtext"><b>等待扩展坞设备</b><small>USB over IP</small></div></div>';
const attr=(label,text)=>'<div><small>'+label+'</small><b>'+safe(text||'—')+'</b></div>';
function mappedDevice(d) {
 const port=/^COM[0-9]+$/i.test(d.port || '') ? d.port : '';
 let name=(d.name || '').trim();
 if (port && name.toUpperCase().endsWith('('+port.toUpperCase()+')'))
   name=name.slice(0,-port.length-2).trimEnd();
 if (d.id && name.toUpperCase().endsWith('('+d.id.toUpperCase()+')'))
   name=name.slice(0,-d.id.length-2).trimEnd();
 if (!name || /^unknown vendor\s*:\s*unknown product$/i.test(name)) name='USB 设备';
 const portTag=port ? '<span class="mapped-port">'+safe(port)+'</span>' : '';
 return '<li class="mapped-device"><div class="mapped-heading"><h4 title="'+safe(d.name)+'">'+safe(name)+'</h4>'+portTag+'</div>'+
   '<div class="mapped-attrs">'+attr('硬件 ID',d.id)+attr('总线编号',d.bus)+attr('连接速率',d.speed)+'</div></li>';
}
function deviceCards(){
 if(!data.devices?.length)return deviceRows();
 if(pc)return '<ul class="mapped-list">'+data.devices.map(mappedDevice).join('')+'</ul>'+
   '<div class="mapped-endpoint"><span>共享端口</span><b>TCP 3240</b></div>';
 return data.devices.map(d=>'<div class="devhead"><div><div class="en">USB / '+safe(d.id)+'</div><h3>'+safe(d.name)+'</h3></div><span class="port">'+(pc?safe(d.port):ic('usb'))+'</span></div><div class="attrs">'+attr('硬件 ID',d.id)+attr('总线编号',d.bus)+attr(pc?'连接速率':'制造商',pc?d.speed:d.maker)+attr('共享端口','TCP 3240')+'</div>').join('');
}
let traffic={link:'off',tx:null,rx:null};
const wire='<i class="wire" aria-hidden="true"><i class="lane tx"><i class="packet"></i></i><i class="lane rx"><i class="packet"></i></i></i>';
const routeAnimations = new Map();
function updateRouteMotion(route, flow, tx, rx) {
 for (const [hop, wire] of Array.from(route?.querySelectorAll('.wire') || []).entries()) {
   for (const direction of ['tx', 'rx']) {
     const key = hop + direction;
     const packet = wire.querySelector('.' + direction + ' .packet');
     let animation = routeAnimations.get(key);
     if (!animation) {
       const positions = direction === 'tx' ? [-44, 100] : [100, -44];
       animation = packet.animate(positions.map(x => ({transform: 'translateX(' + x + '%)'})), {
         duration: 1000, iterations: Infinity, easing: 'linear', iterationStart: hop / 2
       });
       routeAnimations.set(key, animation);
     } else if (animation.effect.target !== packet) {
       // A status render can replace the element while a packet is in flight.
       animation.effect.target = packet;
     }
     const rate = direction === 'tx' ? tx : rx;
     const intensity = Math.min(1, Math.log2(1 + (rate || 0) / 1024) / 10);
     const active = flow === direction || flow === 'both';
     // updatePlaybackRate preserves the current position on the compositor timeline.
     animation.updatePlaybackRate(active ? 1 / (1.9 - intensity * 1.25) : 0);
     packet.style.opacity = String(.55 + intensity * .45);
   }
 }
 if (!route) {
   for (const animation of routeAnimations.values()) animation.cancel();
   routeAnimations.clear();
 }
}
function formatRate(bytes){
 if(bytes==null)return '—';
 if(bytes<1024)return bytes+' B/s';
 if(bytes<1048576)return (bytes/1024).toFixed(1)+' KiB/s';
 return (bytes/1048576).toFixed(1)+' MiB/s';
}
function paintRoute(){
 const route=document.querySelector('.routepane .route');
 if(!route){updateRouteMotion(null);return}
 const {link,tx,rx}=traffic;
 const online=link==='online', known=tx!=null && rx!=null;
 const flow=!online?'off':!known?'unknown':tx>0 && rx>0?'both':tx>0?'tx':rx>0?'rx':'idle';
 route.dataset.flow=flow;
 updateRouteMotion(route,flow,tx,rx);
 const text={off:'未连接',checking:'正在检查连接',unreachable:'对端未响应',online:'对端已连通'}[link];
 const pane=route.closest('.routepane');
 const status=pane.querySelector('.status');
 if(status.lastChild?.nodeType===Node.TEXT_NODE)status.lastChild.nodeValue=text;
 pane.dataset.link=link;
 const rates=pane.querySelector('.route-rates');
 rates.hidden=!online;
 rates.children[0].textContent='↑ '+formatRate(tx);
 rates.children[1].textContent='↓ '+formatRate(rx);
 const direction=flow==='both' && tx>rx*4?'以发送为主':flow==='both' && rx>tx*4?'以接收为主':({both:'双向传输',tx:'正在发送',rx:'正在接收',idle:'空闲',unknown:'采样中'})[flow];
 rates.children[2].textContent=direction || '';
}
const route = () => '<div class="route">'+pt(pc?'pc':'tab',pc?'此电脑':'此平板',value('local'))+wire+(data.settings?.mode==='lan'?'':pt('relay','中转服务器','WireGuard')+wire)+pt(pc?'tab':'pc',pc?'移动端':'Windows 主机',value('peer'))+'</div><div class="route-rates" title="当前网络接口的每秒总收发字节数"><span></span><span></span><b></b></div>';
const stats = () => '<div class="spec">'+[['res','分辨率'],['fps','目标 FPS'],['rate','Mbps 目标']].map(([k,t])=>'<div><b>'+value(k)+'</b><small>'+t+'</small></div>').join('')+'</div>';
const xfer = () => '<div class="fileline"><span class="line">'+ic('file')+safe(data.file || '等待传输')+'</span></div><div class="meter"><i style="width:'+Math.min(100,Math.max(0,Number(data.percent)||0))+'%"></i></div><div class="tilefoot"><span>断点续传</span><code>'+safe(data.percent == null?'':data.percent+'%')+'</code></div>';
const strip = () => '<div class="sessionstrip"><b>'+(pc?'主机服务':'会话状态')+'</b><span><i class="dot"></i>'+value('service')+'</span><button class="mini push" data-act="config">连接设置</button><code>'+value('local')+'</code></div>';
function desktopPreview(){
 return `<div class="wall desktop-preview">
   <div class="preview-side"><small>远程主机</small><b>电脑接入</b></div>
   <img class="desktop-frame" alt="Windows 桌面实时预览" hidden>
   <div class="preview-side"><small class="preview-size"></small><b>远程桌面</b></div>
   <div class="preview-empty"><b>Windows 桌面</b><span></span></div>
 </div>`;
}
function home(){return '<div class="matrix"><div class="column">'+(pc?pane(cap(data.settings?.mode==='lan'?'局域网直连':'隧道同步',badge(value('status')))+route(),'routepane'):desktopPreview())+pane(cap('文件传输',btn('任务详情','files','mini'))+xfer(),'filepane')+'</div><div class="column">'+pane(cap('串流参数','<i class="hudmark"></i>')+stats())+pane(cap(pc?'已接入设备':'扩展坞设备',btn('查看','devices','mini'))+'<div class="compact">'+deviceRows()+'</div>')+'<div class="buttons">'+(pc?btn('查看会话','config','btn','ar'):btn('进入桌面','desktop','btn','play'))+btn(pc?'发送文件':'串流设置',pc?'send':'stream-page','btn secondary',pc?'upload':'gear')+'</div></div></div>'+strip()}
const usbStates={off:'未接入设备',idle:'已接入 · 空闲',busy:'USB 数据传输中',unknown:'USB 状态未知'};
const usbMode=()=>Object.prototype.hasOwnProperty.call(usbStates,data.usbFlow)?data.usbFlow:'unknown';
function deviceRouting(){
 const rows=(data.routing||[]).map(d=>{
   const action=(computer,label)=>{
     const unavailable=d.inputOnly && computer;
     const attr=unavailable?' disabled':' data-act="usb-route:'+safe(d.key)+':'+(computer?'computer':'local')+'"';
     return '<button class="btn secondary" aria-pressed="'+(!d.flash && d.computer===computer)+'"'+attr+'>'+label+'</button>';
   };
   return '<li class="mapped-device"><div class="mapped-heading"><h4>'+safe(d.name)+'</h4><small>'+safe(d.kind)+'</small></div>'+
     '<div class="tilefoot"><code>'+safe(d.hardware)+'</code><span>'+safe(d.status)+'</span></div>'+
     '<div class="cfg-actions route-actions">'+action(false,'仅平板使用')+action(true,'共享给电脑')+
     (d.hardware==='0483:3748' && data.settings?.mode!=='lan'?'<button class="btn secondary" aria-pressed="'+!!d.flash+'" data-act="usb-route:'+safe(d.key)+':flash">远程烧录</button>':'')+'</div></li>';
 });
 return pane(cap('设备用途','')+(rows.length?'<ul class="mapped-list">'+rows.join('')+'</ul>':'<p>等待平板识别设备</p>'));
}
function devices(){return '<div class="tablegrid device-layout"><div class="column">'+(pc?pane(cap('设备管理器映射',badge(usbStates[usbMode()]))+deviceCards(),'devcard'):deviceRouting())+'</div><div class="column">'+pane(cap(pc?'自动接入':'共享状态','<i class="hudmark"></i>')+detail('对端地址',value('peer'))+detail('设备数量',String(data.devices?.length||0))+detail('协议','USB/IP'))+btn('设备详情','devinfo','btn secondary','usb')+(pc && data.settings?.mode!=='lan'?btn('远程烧录','flash','btn','upload'):'')+(!pc && data.flashMessage?'<p>'+safe(data.flashMessage)+'</p>':'')+'</div></div>'+pane(cap('接入记录','<span class="en">USB EVENT LOG</span>')+'<div class="queue">'+safe(data.usb || '等待设备接入')+'</div>')+strip()}
function files(){return '<div class="tablegrid"><div class="column">'+pane(cap('当前传输','<i class="hudmark"></i>')+xfer()+'<div class="attrs">'+attr('已确认进度',data.percent==null?'—':data.percent+'%')+attr('完整性校验','SHA-256')+'</div>','transferhero')+'</div><div class="column">'+pane(cap('传输配置','<i class="hudmark"></i>')+detail('断点续传','已启用')+detail('接收位置',value('inbox')))+btn('发送文件','send','btn','upload')+'</div></div>'+pane(cap('传输记录',btn(pc?'打开接收目录':'拖放文件','inbox','mini'))+'<ul class="queue">'+history.map(v=>'<li>'+ic('file')+safe(v)+'</li>').join('')+'</ul>')+strip()}
let frameURL='', previewStatus='等待连接';
function paintPreview(){
 const frame=document.querySelector('.desktop-frame');
 if(!frame)return;
 const wall=frame.parentNode;
 const message=wall.querySelector('.preview-empty span');
 function showPlaceholder(status){
   wall.classList.remove('live');
   frame.hidden=true;
   message.textContent=status;
 }
 if(!frameURL){
   frame.onload=frame.onerror=null;
   frame.removeAttribute('src');
   showPlaceholder(previewStatus);
   return;
 }
 frame.onload=()=>{
   if(!frame.naturalWidth)return;
   wall.querySelector('.preview-size').textContent=frame.naturalWidth+' × '+frame.naturalHeight;
   wall.classList.add('live');
   frame.hidden=false;
 };
 frame.onerror=()=>showPlaceholder('预览暂不可用');
 frame.src=frameURL;
}
window.setPreview=(jpeg,status)=>{
 frameURL=jpeg && current===0 ? 'data:image/jpeg;base64,'+jpeg : '';
 previewStatus=status || '实时';
 paintPreview();
};
let renderedPage = '';
function render(){
 const pageKey = current + '/' + (current === 3 ? settingsSection : '');
 const deviceScroll = pageKey === renderedPage ? document.querySelector('.body')?.scrollTop || 0 : 0;
 renderedPage = pageKey;
 const device=pc?'pc':'pad', name=value('name');
 document.getElementById('root').innerHTML='<section class="screen '+device+'">'+(pc?'<nav class="rail">'+brand+nav(true,current)+'<div class="railbottom"><div class="en">WINDOWS HOST</div><b>'+name+'</b><small>'+value('local')+'</small></div></nav>':'')+'<div class="device"><header class="bar">'+(pc?'<span class="local mono">'+name+'　/　'+P[current]+'</span>':brand)+'<button class="statusButton" data-act="config">'+badge(value('status'))+'</button></header><main class="body">'+hero(pc,current)+[home,devices,files,settingsPage][current]()+'</main>'+(pc?'<footer class="pcb"><span>本机 '+name+' · Windows</span><span>'+(data.settings?.mode==='lan'?'LAN':'WIREGUARD')+' / '+value('local')+'</span></footer>':'<nav class="tabnav">'+nav(false,current)+'</nav>')+'</div></section>'; fit();if(deviceScroll)document.querySelector('.body').scrollTop=deviceScroll;paintPreview();paintRoute();if(current===3)updateSettings();
 // Preserve the moving highlight when a status refresh rebuilds the header.
 document.querySelector('.screen').dataset.usbFlow=usbMode();
 for(const signal of document.querySelectorAll('.usb-plot .scope-flow')){
   const period=signal.classList.contains('busy')?650:3200;
   signal.style.animationDelay=-(performance.now()%period)+'ms';
 }
}
function fit() {
 const screen = document.querySelector('.screen');
 if (!screen) return;
 const portrait = innerWidth < innerHeight && innerWidth < 760;
 document.body.classList.toggle('portrait', portrait);
 if (handset || portrait) {
   screen.style.cssText = '';
   return;
 }
 const scale = Math.min(innerWidth / 1030, innerHeight / 660);
 screen.style.width = innerWidth / scale + 'px';
 screen.style.height = innerHeight / scale + 'px';
 screen.style.transform = 'scale(' + scale + ')';
}
function navigate(page){
 if(page===current)return;
 current=page;
 native('page'+page);
 render();
}
window.setDock = s => {
 const previous=data, oldPage=current;
 if(Array.isArray(s.fileHistory))history=s.fileHistory;
 else if(s.file && s.file!==data.file){history.unshift(s.file);history=history.slice(0,30)}
 if(!pc && s.page!=null && (!previous.name || s.pageRequest!==previous.pageRequest))current=s.page;
 if(pc && !previous.name && s.initialSetup)current=3;
 data=s;
 if(current===3 && oldPage===3 && previous.name && settingsSection==='tunnels'){wgStatus();return}
 if(current===3 && oldPage===3 && previous.name && settingsSection==='connection' && previous.settings?.mode===s.settings?.mode)updateSettings(previous);
 else render();
};
document.addEventListener('click',e=>{
 const el=e.target.closest('button');if(!el || el.disabled)return;
 if(el.hasAttribute('data-nav')){
   if(el.dataset.nav==='3' && current===3 && settingsSection!=='connection'){settingsSection='connection';render();return}
   settingsSection='connection';navigate(Number(el.dataset.nav));return
 }
 const a=el.dataset.act;
 if(a==='tunnels-page'){settingsSection='tunnels';render();wgList();return}
 if(a==='stream-page' || a==='connection-page' || a==='config' || (!pc && a==='devinfo')){
   settingsSection=a==='stream-page'?'stream':'connection';
   if(current===3)render();else navigate(3);
 }else if(a==='profile-editor')openProfileEditor();
 else if(a==='files'||a==='devices')navigate(a==='files'?2:1);
 else if(a)native(a);
});
window.chrome?.webview?.addEventListener('message',e=>{if(e.data?.kind==='wg')window.wgReply(e.data);else if(e.data?.kind==='traffic'){traffic=e.data;paintRoute()}else window.setDock(e.data)});
window.addEventListener('resize',fit);render();native('ready');
