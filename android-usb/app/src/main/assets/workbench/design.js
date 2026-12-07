const P=['工作台','扩展坞','文件','设置'],keys=['home','usb','file','gear'];const paths={home:'<path d="m3 11 9-8 9 8M5 10v10h5v-6h4v6h5V10"/>',usb:'<path d="M7 8h10v13H7zM9 3h6v5H9zM11 5v1m2-1v1"/>',file:'<path d="M5 3h9l5 5v13H5zM14 3v6h5M8 14h8M8 17h6"/>',pc:'<rect x="2" y="4" width="20" height="13" rx="1"/><path d="M12 17v3m-5 1h10"/>',tab:'<rect x="2" y="5" width="20" height="14" rx="2"/><path d="M11 16h2"/>',relay:'<path d="M6 3h12v15H6zM8 7h8M8 11h8M9 15h1m2 3v3m-5 0h10"/>',play:'<path d="m6 3 14 9-14 9z"/>',ar:'<path d="M3 12h17m-6-6 6 6-6 6"/>',ok:'<path d="m4 11 5 5L20 5"/>',clock:'<circle cx="12" cy="12" r="9"/><path d="M12 6v6l4 2"/>',upload:'<path d="M12 15V3m-5 5 5-5 5 5M4 15v5h16v-5"/>',close:'<path d="m6 6 12 12M18 6 6 18"/>',gear:'<circle cx="12" cy="12" r="4"/><path d="M10 2h4l1 3 3 1 3 3-2 3 1 3-2 3-4 1-1 3h-3l-1-3-4-1-2-3 1-3-2-3 3-3 3-1z"/>'};
const ic=k=>'<svg class="icon" viewBox="0 0 24 24" aria-hidden="true">'+paths[k]+'</svg>', brand='<div class="brand"><i class="logo"></i>RemoteDock</div>', badge=t=>'<span class="status"><i class="led"></i>'+t+'</span>', btn=(t,a,kind='btn',k='')=>'<button class="'+kind+'" data-act="'+a+'">'+(k?ic(k):'')+t+'</button>', cap=(t,x='')=>'<div class="cap"><h3>'+t+'</h3>'+x+'</div>', pane=(body,c='')=>'<section class="pane '+c+'">'+body+'</section>';
const nav=(pc,cur)=>P.map((n,i)=>'<button class="'+(pc?'navitem':'tabbtn')+(cur===i?' on':'')+'" data-nav="'+i+'" aria-current="'+(cur===i?'page':'false')+'">'+ic(keys[i])+n+'</button>').join('');
function usbDiagram(branches){
 const slots=[null,null,null];
 (Array.isArray(branches)?branches:[]).slice(0,3).forEach((dev,index)=>{
   const slot=Number.isInteger(dev.slot)?dev.slot:index;
   if(slot>=0 && slot<3)slots[slot]=dev;
 });
 const paths=[
   [60,20,'M18 60H51L71 39','M141 39L157 20H183'],
   [39,39,'M18 39H71','M141 39H183'],
   [18,58,'M18 18H51L71 39','M141 39L157 58H183']
 ];
 const line=(d,state)=>'<path class="scope-signal" d="'+d+'"/>'+(state==='off'?'':'<path class="scope-flow '+state+'" pathLength="100" d="'+d+'"/>');
 const node=(x,y)=>'<rect class="scope-nodes" x="'+(x-3)+'" y="'+(y-3)+'" width="6" height="6"/>';
 const pair=([leftY,rightY,left,right],i)=>{
   const dev=slots[i], state=dev?(dev.state==='busy'?'busy':'idle'):'off';
   return '<g class="usb-branch" data-state="'+state+'"><title>'+(dev?safe(dev.id):'未接入')+'</title>'+line(left,state)+line(right,state)+node(18,leftY)+node(183,rightY)+'</g>';
 };
 const trunk=slots.some(dev=>dev?.state==='busy')?'busy':slots.some(Boolean)?'idle':'off';
 return '<svg class="scope-plot usb-plot" viewBox="0 0 212 80" aria-hidden="true">'+paths.map(pair).join('')+'<g class="usb-spine" data-state="'+trunk+'">'+line('M71 39H141',trunk)+node(108,39)+'</g></svg>';
}
function scopeGraphic(pageIndex){
 if(pageIndex===0 || pageIndex===3)return '';
 if(pageIndex===1)return usbDiagram(data.usbBranches);
 return '<svg class="scope-plot" viewBox="0 0 212 80" aria-hidden="true">'+'<g class="scope-grid"><path d="M24 24h160M24 58h160m-160-4v7m40-7v7m40-7v7m40-7v7m40-7v7"/></g><path d="M24 39h160" stroke="#655674" stroke-width="20" stroke-dasharray="5 3"/><path d="M24 39h82.5" stroke="#bde55b" stroke-width="20" stroke-dasharray="5 3"/>'+'</svg>';
}
function hero(pc,cur){const en=[pc?'HOST CONTROL':'MOBILE CONTROL','USB / DEVICE CONTROL','FILE / TRANSFER CONTROL','SYSTEM / SETTINGS'][cur];const title=[pc?'主机同步控制':'远程接入控制',pc?'扩展坞控制':'扩展坞共享','文件传输','工作台设置'][cur];return '<div class="hero"><div class="en">'+en+'</div><h2>'+title+'</h2><code>'+value('name')+'　/　'+[data.settings?.mode==='lan'?'LAN':'WIREGUARD','USB OVER IP','RESUMABLE TRANSFER',data.settings?.mode==='lan'?'LAN / SESSION':'WIREGUARD / SESSION'][cur]+'</code>'+scopeGraphic(cur)+'<span class="hero-stamp" aria-hidden="true"><b>机密</b><small>TOP SECRET</small></span><div class="hero-unit"><span class="unit-icon">'+ic(pc?'pc':'tab')+'</span><div class="unit-name"><small>'+(pc?'WINDOWS':value('brand'))+'</small><strong>'+value('name')+'</strong></div></div></div>'}
const pt=(k,n,ip)=>'<div class="point"><i>'+ic(k)+'</i><b>'+n+'</b><code>'+ip+'</code></div>';
const detail=(k,v)=>'<div class="dtrow"><span>'+k+'</span><b>'+v+'</b></div>';
