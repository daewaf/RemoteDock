let settingsSection='connection';
function streamPage(){
 const host=pc?data.local:data.peer;
 const actions=pc?btn('管理桌面应用','sun-apps','btn secondary')+btn('首次配对 / PIN','sun-pin','btn'):
     btn('分辨率、帧率、码率与输入','settings','btn secondary','gear')+
     btn('DockKeys 加密转发','dockkeys','btn secondary')+btn('进入桌面','desktop','btn','play');
 return '<div class="tablegrid"><div class="column">'+pane(cap('远程桌面参数','<i class="hudmark"></i>')+stats()+
   detail('目标电脑',safe(host||'请先填写电脑 IP'))+detail('移动端',value(pc?'peer':'local')))+
   '</div><div class="column">'+pane(cap(pc?'Sunshine 主机':'Moonlight 串流')+
   '<div class="cfg-actions">'+actions+'</div>')+btn('返回连接设置','connection-page','btn secondary')+'</div></div>';
}

function openProfileEditor(){
 const dialog=document.createElement('dialog');
 dialog.className='cfg-editor';
 dialog.innerHTML='<form method="dialog"><h3>导入服务器配置</h3>'+
   '<label class="cfg-field">本机的 WireGuard 配置<textarea required maxlength="65536" autocomplete="off" spellcheck="false" rows="9" placeholder="[Interface] …&#10;[Peer] …"></textarea></label>'+
   '<p>服务器地址和端口使用配置中 Peer 的 Endpoint。导入后填写另一台设备的隧道 IP。</p>'+
   '<div class="cfg-actions"><button type="button" class="btn secondary">取消</button><button class="btn">导入配置</button></div></form>';
 document.body.append(dialog);
 const input=dialog.querySelector('textarea');
 dialog.querySelector('button').onclick=()=>dialog.close();
 dialog.querySelector('form').onsubmit=e=>{e.preventDefault();const profile=input.value.trim();if(!profile)return;input.value='';dialog.close();native('profile-text:'+profile)};
 dialog.onclose=()=>{input.value='';dialog.remove()};
 dialog.showModal();
}

function settingsPage() {
 if(settingsSection==='tunnels')return '<section id="wg-library" aria-label="WireGuard 隧道"></section>';
 if(settingsSection==='stream')return streamPage();
 const status = key => '<strong class="cfg-value" data-value="'+key+'"></strong>';
 const row = (label, content) => '<div class="cfg-row"><span>'+label+'</span>'+content+'</div>';
 const field = (label, key, control) => '<label class="cfg-field"><span>'+label+'</span>'+control+'</label>';
 const ip = (label,key) => field(label,key,'<input data-field="'+key+'" inputmode="decimal" autocomplete="off" spellcheck="false" maxlength="15">');
 const toggle = (label,key) => '<label class="cfg-switch"><input type="checkbox" data-field="'+key+'"><span>'+label+'</span></label>';
 const action = (label,key,primary=false) => btn(label,key,primary?'btn':'btn secondary');
 const card = (title,body) => pane(cap(title,'<i class="hudmark"></i>')+body,'cfg-card');
 const buttons = (...items) => '<div class="cfg-actions">'+items.join('')+'</div>';
 const direct=data.settings?.mode==='lan';
 const mode=field('连接方式','mode','<select data-field="mode"><option value="tunnel">WireGuard 隧道</option><option value="lan">局域网直连</option></select>');
 const tunnel = pc
   ? field('WireGuard 隧道','tunnel','<select data-field="tunnel"></select>')
   : toggle('使用工作台内的 WireGuard','managed');
 const network = card('服务器与连接',mode+(direct?'<p>连接同一可信局域网后，填写两台设备的无线或有线 IPv4 地址。</p>':tunnel+row('中转服务器',status('endpoint')))+'<div class="cfg-addresses">'+
   ip(pc?'电脑 IPv4':'平板 IPv4','local')+ip(pc?'手机 / 平板 IPv4':'电脑 IPv4','peer')+'</div>'+
   buttons(action('连接','session',true),direct?'':action('WireGuard 隧道','tunnels-page'),pc || direct?'':action('断开内置隧道','vpn-down'))+
   '<p class="cfg-error" role="alert" data-value="error"></p>');
 const service = pc ? card('主机服务',
   row('Sunshine',status('sunshine')+action('启动主机','sunshine'))+
   (direct?'':row('WireGuard',status('wireguard')+action('启动隧道','start-tunnel')))+
   toggle('自动接入扩展坞','autoUsb')+toggle('登录 Windows 后恢复本次连接','restore')+
   buttons(action('检查扩展坞驱动','driver'),action('远程桌面参数','stream-page'))) :
   card('会话与权限',row('电脑连接',status('peerStatus'))+row('USB 共享',status('usbStatus'))+
   buttons(action('重新检查连接','verify'),action('悬浮圆章权限','overlay'),action('允许使用 USB 相机','camera'))+
   buttons(action('进入桌面','desktop'),action('远程桌面参数','stream-page')));
 const files = card('文件收发',row('接收目录',status('inbox'))+
   buttons(action('发送文件','send'),pc?action('选择目录','folder'):action('发送分享的文件','shared'),pc?action('打开目录','inbox'):''));
 return '<div class="tablegrid cfg-grid"><div class="column">'+network+files+'</div><div class="column">'+service+'</div></div>'+
   card(pc?'运行日志':'运行状态','<pre tabindex="0" class="cfg-log" data-value="log"></pre>');
}

// Update controls in place so telemetry cannot interrupt typing or scroll a reader away.
function updateSettings(previous = {}) {
 const cfg = data.settings || {}, prior = previous.settings || {};
 const locked = !!(cfg.active || cfg.busy);
 const values = {...cfg, endpoint:cfg.endpoint || '使用所选隧道的服务器', inbox:data.inbox};
 for (const node of document.querySelectorAll('[data-value]')) {
   const key=node.dataset.value, next=String(values[key] || (key==='error'?'':'—'));
   if (node.textContent===next) continue;
   const follow=key==='log' && node.scrollHeight-node.scrollTop-node.clientHeight<4;
   node.textContent=next;
   if(follow) node.scrollTop=node.scrollHeight;
 }
 for (const node of document.querySelectorAll('[data-field]')) {
   const key=node.dataset.field;
   node.disabled=locked || (key==='mode' && !!cfg.vpn || key==='managed' && (!cfg.configured || cfg.vpn));
   if(key==='tunnel' && JSON.stringify(prior.tunnels)!==JSON.stringify(cfg.tunnels))
     node.replaceChildren(...(cfg.tunnels||[]).map(t=>new Option(t,t)));
   if(node.type==='checkbox') node.checked=!!cfg[key];
   else {
     const next=key==='mode'?cfg.mode:key==='tunnel'?cfg.tunnel:data[key];
     const old=key==='mode'?prior.mode:key==='tunnel'?prior.tunnel:previous[key];
     if(next!==old && node!==document.activeElement) node.value=next||'';
   }
 }
 for(const b of document.querySelectorAll('.cfg-card [data-act]')){
   const a=b.dataset.act;
   b.disabled=!data.settings;
   if(a==='session'){b.textContent=cfg.active?'断开连接':pc?'连接设备':'连接电脑';b.disabled=!!cfg.busy || !data.settings}
   if(a==='profile' || a==='profile-editor')b.disabled=locked || !!cfg.vpn;
   if(a==='vpn-down'){b.hidden=!cfg.vpn || !!cfg.active;b.disabled=!!cfg.busy}
   if(a==='folder')b.disabled=locked;
   if(a==='shared'){b.hidden=!cfg.shared;b.textContent='发送分享的文件（'+(cfg.shared||0)+'）'}
   if(['send','verify','shared'].includes(a))b.disabled=!cfg.files;
   if(a==='camera')b.hidden=!cfg.camera;
   if(a==='desktop')b.disabled=!!cfg.busy || !data.peer;
   if(a==='sunshine')b.disabled=cfg.sunshine==='运行中';
   if(a==='start-tunnel')b.disabled=!cfg.tunnel || cfg.wireguard==='运行中';
 }
 const led=document.querySelector('.statusButton .status');
 if(led?.lastChild)led.lastChild.nodeValue=data.status||'—';
 const local=document.querySelector('.pcb span:last-child');
 if(local)local.textContent=(cfg.mode==='lan'?'LAN / ':'WIREGUARD / ')+(data.local||'—');
 const rail=document.querySelector('.railbottom small');
 if(rail)rail.textContent=data.local||'—';
}
document.addEventListener('change',e=>{
 const el=e.target, key=el.dataset.field;
 if(key && !el.disabled)native('field:'+key+':'+(el.type==='checkbox'?el.checked:el.value));
});
