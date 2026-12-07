// Run only against an isolated WebView containing test keys and a fresh RemoteDock profile.
import {execFileSync} from 'node:child_process';
import assert from 'node:assert/strict';
const [port,mode,platform]=process.argv.slice(2);
const pages=await (await fetch('http://127.0.0.1:'+port+'/json/list')).json();
const page=pages.find(p=>p.url==='https://workbench.remotedock.invalid/index.html'||p.url==='file:///android_asset/workbench/index.html');
assert(page,'工作台页面未就绪');
const socket=new WebSocket(page.webSocketDebuggerUrl);
await new Promise((resolve,reject)=>{socket.onopen=resolve;socket.onerror=reject});
let seq=0;
async function evaluate(expression){
 const id=++seq;
 const result=await new Promise((resolve,reject)=>{
   const timeout=setTimeout(()=>reject(Error('工作台响应超时')),mode==='apply'?95000:18000);
   function onMessage(event){const r=JSON.parse(event.data);if(r.id===id){clearTimeout(timeout);socket.removeEventListener('message',onMessage);resolve(r)}}
   socket.addEventListener('message',onMessage);
   socket.send(JSON.stringify({id,method:'Runtime.evaluate',params:{expression,returnByValue:true,awaitPromise:true}}));
 });
 if(result.result?.exceptionDetails)throw Error(result.result.exceptionDetails.exception?.description?.slice(0,180)||'界面检查失败');
 return result.result?.result?.value;
}
try{
 if(mode==='connect'||mode==='desktop'){await evaluate("native("+JSON.stringify(mode==='connect'?'session':'desktop')+")");}
 else if(mode==='shared'){await evaluate("(()=>{settingsSection='connection';current=3;render();const b=document.querySelector('[data-act=shared]');if(!b||b.disabled||b.hidden)throw Error('没有待发送文件');b.click()})()");}
 else if(mode==='state'){
   console.log(await evaluate("({status:data.status,local:data.local,peer:data.peer,session:data.settings.active,vpn:data.settings.vpn,error:data.settings.error,service:data.service})"));
 }else{
 const common=JSON.stringify({mode,platform});
 let conf='';
 if(mode==='seed'&&platform==='android'){
   conf=execFileSync(process.env.ADB,['-s','emulator-5580','shell','cat','/sdcard/Download/rd-first.conf'],{encoding:'utf8'});
 }
 const report=await evaluate('('+ exercise.toString()+')('+common+','+JSON.stringify(conf)+')');
 console.log(report);
 }
}finally{socket.close()}

async function exercise({mode,platform},conf){
 const wait=async (fn,limit=100)=>{for(let i=0;i<limit;i++){const r=fn();if(r)return r;await new Promise(r=>setTimeout(r,50))}throw Error('等待界面超时 '+(document.querySelector('#wg-library [role=status]')?.textContent||''))};
 const click=(selector)=>{const el=document.querySelector(selector);if(!el||el.disabled)throw Error('操作不可用 '+selector);el.click()};
 const button=k=>'[data-wg="'+k+'"]';
 if(current!==3)navigate(3);
 if(!document.querySelector('#wg-library'))click('[data-act="tunnels-page"]');
 await wait(()=>document.querySelector('.wg-rows')?.textContent);
 const rows=()=>wgCall('list').then(x=>x.rows);
 const before=await rows();
 if(mode==='reopen'||mode==='active'){
   if(before.length!==2)throw Error('重开后配置数量错误');
   return {saved:before.map(r=>r.name),selected:before.filter(r=>r.selected).map(r=>r.name),connected:!!data.settings.active};
 }
 const fill=(key,value,target=document)=>{target.querySelector('[data-wg-field="'+key+'"]').value=value};
 if(mode==='apply'){
   const row=before.find(r=>r.name==='测试 A');
   click('[data-wg="apply"][data-id="'+row.id+'"]');
   await wait(()=>document.querySelector('.wg-rows')?.textContent.includes('当前配置'),1750);
   return {selected:(await rows()).find(r=>r.selected)?.name,local:data.local,remote:data.peer};
 }
 if(mode==='seed'){
   if(before.length)throw Error('需要空的测试目录');
   if(conf){
     click(button('paste'));document.querySelector('textarea').value=conf;click(button('parse'));
   }else{
     click(button('new'));click(button('generate'));
     await wait(()=>document.querySelector('[data-wg-field=derived]')?.value);
     fill('Address','10.203.18.2/32');fill('PublicKey',(await wgCall('keys')).publicKey);
     fill('Endpoint','127.0.0.1:51792');fill('AllowedIPs','10.203.18.4/32');
   }
   await wait(()=>document.querySelector('[data-wg-field=derived]')?.value);
   fill('name','测试 A');fill('remote',platform==='android'?'10.203.17.2':'10.203.18.4');
   click('[type=submit]');await wait(()=>document.querySelector('.wg-rows')?.textContent.includes('测试 A'));
   return {saved:(await rows()).length,connected:!!data.settings.active};
 }
 if(mode==='second'){
   const a=before.find(r=>r.name==='测试 A');
   click('[data-wg="copy"][data-id="'+a.id+'"]');
   await wait(()=>document.querySelector('.wg-form'));
   fill('name','测试 B');fill('ListenPort','51822');fill('MTU','1380');fill('DNS','192.0.2.53');
   if(platform==='android')fill('ExcludedApplications','com.android.chrome');
   click(button('add-peer'));const p=[...document.querySelectorAll('.wg-peer')].at(-1);
   const keys=await wgCall('keys');
   fill('PublicKey',keys.publicKey,p);fill('PresharedKey',keys.privateKey,p);
   fill('PersistentKeepalive','15',p);fill('Endpoint','example.test:51823',p);fill('AllowedIPs','192.0.2.128/25',p);
   click('[type=submit]');await wait(()=>document.querySelector('.wg-rows')?.textContent.includes('测试 B'));
   const result=await rows(),b=result.find(r=>r.name==='测试 B');
   const copy=parseTunnel((await wgCall('read',{id:b.id})).conf);
   if(copy.peers.length!==2 || copy.peers[1].PresharedKey!==keys.privateKey || copy.local.MTU!=='1380')throw Error('节点或选项丢失');
   return {count:result.length,peers:copy.peers.length,selected:result.filter(r=>r.selected).map(r=>r.name),connected:!!data.settings.active};
 }
}
