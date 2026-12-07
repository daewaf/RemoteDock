const wgRequests=new Map();
let wgSequence=0;
function wgCall(op,fields={}){
 const seq=++wgSequence;
 return new Promise((resolve,reject)=>{
   wgRequests.set(seq,{resolve,reject});
   native('wg:'+JSON.stringify({...fields,seq,op}));
 });
}
window.wgReply=reply=>{
 const request=wgRequests.get(reply.seq);
 if(!request)return;
 wgRequests.delete(reply.seq);
 if(reply.error)request.reject(new Error(reply.error));else request.resolve(reply.value);
};
const interfaceKeys=['PrivateKey','Address','ListenPort','DNS','MTU','Table','IncludedApplications','ExcludedApplications'];
const peerKeys=['PublicKey','PresharedKey','PersistentKeepalive','Endpoint','AllowedIPs'];
function parseTunnel(text){
 const result={local:{},peers:[]};
 let section=null,keys=[];
 for(const raw of text.split(/\r?\n/)){
   const line=raw.split('#')[0].trim();
   if(!line)continue;
   if(/^\[interface\]$/i.test(line)){
     if(section)throw Error('配置只能有一个本地接口。');
     section=result.local;keys=interfaceKeys;continue;
   }
   if(/^\[peer\]$/i.test(line)){
     if(!section)throw Error('配置需要先填写本地接口。');
     section={};result.peers.push(section);keys=peerKeys;continue;
   }
   const pos=line.indexOf('='),key=keys.find(k=>k.toLowerCase()===line.slice(0,pos).trim().toLowerCase());
   if(pos<1 || !key || (pc && key.endsWith('Applications')) || (!pc && key==='Table'))
     throw Error('配置含本平台无法应用的字段，请检查后再导入。');
   if(section[key] && !['Address','DNS','AllowedIPs','IncludedApplications','ExcludedApplications'].includes(key))throw Error('配置含重复字段。');
   section[key]=[section[key],line.slice(pos+1).trim()].filter(Boolean).join(', ');
 }
 if(!section)throw Error('未找到 WireGuard 配置。');
 return result;
}
function wgButton(label,cmd,id='',primary=false){
 return '<button type="button" class="btn'+(primary?'':' secondary')+'" data-wg="'+cmd+'" data-id="'+safe(id)+'">'+safe(label)+'</button>';
}
const wgRoot=()=>document.querySelector('#wg-library');
function wgStatus(){
 const cfg=data.settings||{};
 for(const button of document.querySelectorAll('[data-wg="apply"]')){
   button.disabled=!!(cfg.active||cfg.busy||cfg.vpn);
   button.title=button.disabled?'先断开当前连接，再启用另一套隧道':'使用这套隧道和设备地址';
 }
}
async function wgList(note=''){
 const root=wgRoot();if(!root)return;
 root.innerHTML=pane(cap('WireGuard 隧道')+'<div class="cfg-actions">'+wgButton('新建隧道','new','',true)+wgButton('从文件导入','file')+wgButton('粘贴配置','paste')+btn('返回连接设置','connection-page','btn secondary')+'</div><p role="status"></p><div class="wg-rows"></div>');
 root.querySelector('[role=status]').textContent=note;
 try{
   const {rows}=await wgCall('list');
   const target=root.querySelector('.wg-rows');if(!target)return;
   target.innerHTML=rows.length?rows.map(r=>'<div class="cfg-row"><div><strong>'+safe(r.name)+'</strong><small>'+safe(r.remote||'待填写对方 IP')+(r.selected?' · 当前配置':'')+'</small></div><div class="cfg-actions">'+
     wgButton(r.selected?'查看配置':'编辑','edit',r.id)+wgButton('复制','copy',r.id)+(r.selected?'':wgButton('启用','apply',r.id)+wgButton('删除','delete',r.id))+'</div></div>').join(''):'<p>尚未保存隧道。</p>';
   wgStatus();
 }catch(e){wgError(e)}
}
function wgError(e){const n=wgRoot()?.querySelector('[role=status]');if(n)n.textContent=e.message}
function wgField(label,key,val='',options={}){
 const {type='text',hint='',readonly=false,required=false}=options;
 return '<label class="cfg-field"><span>'+safe(label)+'</span><input autocomplete="off" spellcheck="false" data-wg-field="'+key+'" type="'+type+'" value="'+safe(val)+'" placeholder="'+safe(hint)+'"'+(readonly?' readonly':'')+(required?' required':'')+'></label>';
}
function wgPeer(p){
 return '<fieldset class="wg-peer"><legend>远端节点（Peer）</legend><div class="wg-fields">'+
 wgField('节点公钥','PublicKey',p.PublicKey,{required:true})+wgField('预共享密钥','PresharedKey',p.PresharedKey,{type:'password',hint:'可选'})+
 wgField('对端地址与端口','Endpoint',p.Endpoint,{hint:'域名或 IP:端口'})+wgField('连接保活间隔（秒）','PersistentKeepalive',p.PersistentKeepalive,{hint:'可选'})+
 wgField('路由的 IP 地址（段）','AllowedIPs',p.AllowedIPs,{hint:'多个网段用逗号分隔'})+'</div>'+wgButton('移除节点','remove-peer')+'</fieldset>';
}
async function wgEdit(row={},selected=false){
 const parsed=row.conf?parseTunnel(row.conf):{local:{},peers:[{}]};
 const l=parsed.local,root=wgRoot();if(!root)return;
 root.innerHTML='<form class="wg-form">'+pane(cap('本地接口（Interface）')+
 '<div class="wg-fields">'+wgField('隧道名称','name',row.name,{required:true})+wgField(pc?'平板 / 手机 IPv4':'电脑 IPv4','remote',row.remote)+
 wgField('私钥','PrivateKey',l.PrivateKey,{type:'password',required:true})+wgField('本机公钥','derived','',{readonly:true})+
 wgField('本机隧道地址（CIDR）','Address',l.Address,{required:true})+wgField('监听端口','ListenPort',l.ListenPort,{hint:'随机'})+
 wgField('DNS 服务器','DNS',l.DNS,{hint:'可选，多个地址用逗号分隔'})+wgField('MTU','MTU',l.MTU,{hint:'自动'})+
 (pc?(l.Table?wgField('路由表','Table',l.Table):''):wgField('仅代理这些应用','IncludedApplications',l.IncludedApplications,{hint:'Android 包名，逗号分隔'})+
 wgField('排除这些应用','ExcludedApplications',l.ExcludedApplications,{hint:'与仅代理模式二选一'}))+
 '</div><div class="cfg-actions">'+wgButton('生成新密钥对','generate')+'</div>')+
 pane('<div class="wg-peers">'+parsed.peers.map(wgPeer).join('')+'</div>'+wgButton('添加节点','add-peer'))+
 '<p role="status"></p><div class="cfg-actions">'+wgButton('返回隧道列表','list')+
 (selected?'':'<button type="submit" class="btn">保存配置</button>')+'</div></form>';
 const form=root.querySelector('form');
 form.dataset.id=row.id||'';
 if(selected)for(const el of form.querySelectorAll('input,button:not([data-wg="list"])'))el.disabled=true;
 if(l.PrivateKey)await wgDerive(form);
}
async function wgDerive(form,generate=false){
 const privateInput=form.querySelector('[data-wg-field=PrivateKey]'),pub=form.querySelector('[data-wg-field=derived]');
 const supplied=privateInput.value.trim();pub.value='';
 if(!generate&&!supplied)return;
 try{
  const pair=await wgCall('keys',{privateKey:generate?'':supplied});
  if(form.isConnected && privateInput.value.trim()===supplied){if(generate)privateInput.value=pair.privateKey;pub.value=pair.publicKey}
 }catch{if(form.isConnected)wgError(Error('无法推导本机公钥，请检查私钥。'))}
}
function wgSection(parent,keys){
 return keys.flatMap(k=>{
   const text=parent.querySelector('[data-wg-field="'+k+'"]')?.value.trim();
   if(text && /[\r\n#]/.test(text))throw Error('字段含无效字符。');
   return text?[k+' = '+text]:[];
 });
}
document.addEventListener('submit',async event=>{
 const form=event.target;if(!form.matches('.wg-form'))return;
 event.preventDefault();const submit=form.querySelector('[type=submit]');if(submit.disabled)return;submit.disabled=true;
 try {
  const field=k=>form.querySelector('[data-wg-field="'+k+'"]')?.value.trim()||'';
  if(field('IncludedApplications')&&field('ExcludedApplications'))throw Error('应用过滤只能选择一种模式。');
  const peers=[...form.querySelectorAll('.wg-peer')];if(!peers.length)throw Error('请至少添加一个远端节点。');
  const conf=['[Interface]',...wgSection(form,interfaceKeys),...peers.flatMap(p=>['','[Peer]',...wgSection(p,peerKeys)])].join('\n')+'\n';
  await wgCall('save',{id:form.dataset.id,name:field('name'),remote:field('remote'),conf});await wgList('已保存配置。');
 }catch(e){wgError(e)}finally{submit.disabled=false}
});
document.addEventListener('change',e=>{if(e.target.dataset.wgField==='PrivateKey')wgDerive(e.target.form)});
document.addEventListener('click',async e=>{
 const b=e.target.closest('[data-wg]');if(!b||b.disabled)return;
 const root=wgRoot(),op=b.dataset.wg,id=b.dataset.id;
 try{
  switch(op){
   case 'new':await wgEdit();break;
   case 'list':await wgList();break;
   case 'file':{const row=await wgCall('file');if(row.conf)await wgEdit(row);break}
   case 'paste':root.innerHTML=pane(cap('粘贴 WireGuard 配置')+'<label class="cfg-field">本机配置<textarea rows="10" maxlength="65536" autocomplete="off" spellcheck="false"></textarea></label><p role="status"></p><div class="cfg-actions">'+wgButton('取消','list')+wgButton('载入编辑器','parse','',true)+'</div>');break;
   case 'parse':await wgEdit({conf:root.querySelector('textarea').value});break;
   case 'edit':case 'copy':{const row=await wgCall('read',{id});if(op==='copy'){row.id='';row.name+=' 副本'}await wgEdit(row,b.textContent==='查看配置');break}
   case 'generate':await wgDerive(b.form,true);break;
   case 'add-peer':root.querySelector('.wg-peers').insertAdjacentHTML('beforeend',wgPeer({}));break;
   case 'remove-peer':b.closest('fieldset').remove();break;
   case 'apply':b.disabled=true;await wgCall('apply',{id});await wgList('已启用配置。连接、文件、USB 和串流将使用这套地址。');break;
   case 'delete':b.dataset.wg='confirm-delete';b.textContent='确认删除';break;
   case 'confirm-delete':await wgCall('delete',{id});await wgList('已删除配置。');break;
  }
 }catch(err){wgError(err);wgStatus()}
});
