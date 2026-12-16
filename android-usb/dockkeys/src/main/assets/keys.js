'use strict';
const $ = id => document.getElementById(id);
const bridge = window.DockKeys;
const paths = {
  split:'M3 4h18v16H3zM3 14h18M8 9h1m3 0h1m3 0h1',
  board:'M2 5h20v14H2zM6 9h.5m3.5 0h.5m3.5 0h.5m3.5 0h.5M6 12h.5m3.5 0h.5m3.5 0h.5m3.5 0h.5M8 15h8',
  pad:'M2 4h20v16H2zM2 15h20m-10 0v5',
  bt:'M6 6l12 12-6 4V2l6 4L6 18', chevron:'M6 9l6 6 6-6',
  tune:'M3 6h5m4 0h9M3 12h11m4 0h3M3 18h3m4 0h11M8 4v4m8 2v4m-8 2v4',
  left:'M12 2a7 7 0 0 0-7 7v6a7 7 0 0 0 14 0V9a7 7 0 0 0-7-7Zm0 0v9m-7 0h14M9 6v2',
  right:'M12 2a7 7 0 0 0-7 7v6a7 7 0 0 0 14 0V9a7 7 0 0 0-7-7Zm0 0v9m-7 0h14m-4-5v2',
  wheel:'M9 5l3-3 3 3m0 14-3 3-3-3M10 10a2 2 0 0 1 4 0v4a2 2 0 0 1-4 0z',
  close:'M6 6l12 12M18 6 6 18',
  windows:'M3 5l8-1v7H3zM14 3.5 22 2v9h-8zM3 14h8v7l-8-1zM14 14h8v9l-8-1.5z',
  menu:'M5 3h14v18H5zM8 8h8m-8 4h8m-8 4h5',
  back:'M9 5h13v14H9L2 12zM12 9l6 6m0-6-6 6',
  enter:'M20 5v9H4m6-6-6 6 6 6',
  up:'M12 20V4M5 11l7-7 7 7', down:'M12 4v16m-7-7 7 7 7-7',
  prev:'M20 12H4m7-7-7 7 7 7', next:'M4 12h16m-7-7 7 7-7 7'
};
function icon(name) {
  return '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="'+paths[name]+'"/></svg>';
}
document.querySelectorAll('i[data-icon]').forEach(i => i.innerHTML = icon(i.dataset.icon));
const config = {speed:1.4, sticky:true, vibrate:true, invert:false, layout:'both'};
try { Object.assign(config, JSON.parse(localStorage.dockkeys || '{}')); } catch (_) {}
function save() {
  try { localStorage.dockkeys = JSON.stringify(config); } catch (_) {}
}
function act(name) { if (bridge) bridge.action(name); }
function pulse() { if (config.vibrate) act('pulse'); }
let online = false, lastState, toastTimer;
function notice(text) {
  $('notice').textContent = text;
  $('notice').hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => $('notice').hidden = true, 1400);
}
function hint() { if (!online && $('notice').hidden) notice('请先点右上角连接设备'); }

// Labels are independent of USB usages. The remote computer chooses the keyboard language.
const held = new Map(), armed = new Set(), keyNodes = new Map();
const mainRows = Array.from({length:6}, () => {
  const row = document.createElement('div');
  row.className = 'row';
  $('alpha').append(row);
  return row;
});
function key(parent, usage, label, weight=1, style='', extra='') {
  const button = document.createElement('button');
  button.className = 'key ' + style;
  button.dataset.usage = usage;
  button.setAttribute('aria-label',label);
  if (parent !== $('numeric')) button.style.flexGrow = weight;
  if (paths[label]) button.innerHTML = '<i>'+icon(label)+'</i>';
  else if (label !== 'Space') button.textContent = label;
  if (extra) {
    const secondary = document.createElement('span');
    secondary.className = 'sub';
    secondary.textContent = extra;
    button.append(secondary);
  }
  parent.append(button);
  keyNodes.set(usage, button);
  button.onpointerdown = e => press(e, button, usage);
  button.onpointerup = e => lift(e.pointerId, false);
  button.onpointercancel = button.onlostpointercapture = e => lift(e.pointerId, true);
  return button;
}
function add(row, ...args) { return key(mainRows[row],...args); }
function letters(row, text) { for (const c of text) add(row, c.charCodeAt(0)-61, c); }
add(0,41,'Esc',1.24,'escape');
for (let i=0; i<12; i++) add(0,58+i,'F'+(i+1));
add(1,53,'\u0060',1,'','~');
Array.from('1234567890').forEach((c,i)=>add(1,30+i,c,1,'','!@#$%^&*()'[i]));
add(1,45,'-',1,'','_'); add(1,46,'=',1,'','+'); add(1,42,'back',2,'control');
add(2,43,'Tab',1.5,'control'); letters(2,'QWERTYUIOP');
add(2,47,'[',1,'','{'); add(2,48,']',1,'','}'); add(2,49,'\\',1.5,'','|');
add(3,57,'Caps',1.75,'control'); letters(3,'ASDFGHJKL');
add(3,51,';',1,'',':'); add(3,52,"'",1,'','"'); add(3,40,'Enter',2.25,'accent');
add(4,225,'Shift',1.7,'control'); letters(4,'ZXCVBNM');
add(4,54,',',1,'','<'); add(4,55,'.',1,'','>'); add(4,56,'/',1,'','?');
add(4,229,'Shift',1.3,'control'); add(4,82,'up',1,'arrow');
add(5,224,'Ctrl',1.3,'control'); add(5,227,'windows',1.15,'control'); add(5,226,'Alt',1.15,'control');
add(5,44,'Space',5.1,'space'); add(5,230,'Alt',1.1,'control'); add(5,101,'menu',1,'control'); add(5,228,'Ctrl',1.2,'control');
add(5,80,'prev',1,'arrow'); add(5,81,'down',1,'arrow'); add(5,79,'next',1,'arrow');
const numberKeys = [
  [70,'PrtSc'],[76,'Del'],[75,'PgUp'],[78,'PgDn'],
  [83,'Num'],[84,'/'],[85,'*'],[86,'−'],
  [95,'7'],[96,'8'],[97,'9'],[87,'+'],
  [92,'4'],[93,'5'],[94,'6'],
  [89,'1'],[90,'2'],[91,'3'],[88,'enter'],
  [98,'0'],[99,'.']
];
for (const [usage,name] of numberKeys) {
  const node = key($('numeric'),usage,name,1,usage===88?'accent':'');
  if (usage === 87 || usage === 88) node.style.gridRow = 'span 2';
  if (usage === 98) node.style.gridColumn = 'span 2';
}
function snapshot() {
  const active = new Set(armed);
  for (const key of held.values()) active.add(key.usage);
  let mods = 0;
  const codes = [];
  for (const usage of active) {
    if (usage >= 224) mods |= 1 << (usage-224);
    else codes.push(usage);
  }
  for (const [usage, node] of keyNodes) {
    node.classList.toggle('held', active.has(usage) && !armed.has(usage));
    node.classList.toggle('armed', armed.has(usage));
  }
  if (online && bridge) bridge.key(mods,...codes.concat([0,0,0,0,0,0]).slice(0,6));
}
function press(e, node, usage) {
  e.preventDefault();
  node.setPointerCapture(e.pointerId);
  if (usage < 224 && [...held.values()].filter(k => k.usage < 224).length >= 6) return;
  hint();
  pulse();
  const anotherKey = [...held.values()].some(k => k.usage < 224);
  if (usage < 224) for (const k of held.values()) k.used = true;
  held.set(e.pointerId,{usage,used:anotherKey,time:performance.now()});
  snapshot();
}
function lift(id, cancel) {
  const key = held.get(id);
  if (!key) return;
  held.delete(id);
  if (key.usage >= 224) {
    if (armed.has(key.usage)) armed.delete(key.usage);
    else if (!cancel && !key.used && config.sticky && performance.now()-key.time<400) armed.add(key.usage);
  } else if (![...held.values()].some(k=>k.usage<224)) {
    if (armed.size) snapshot();
    armed.clear();
  }
  if (cancel) armed.clear();
  snapshot();
}

const pad = $('pad'), touches = new Map(), buttons = new Map();
let drag = false, multi = false, moved = false, startTime = 0, holdTimer, wheel = 0, dx = 0, dy = 0;
function mouse(x=0,y=0,scroll=0,tap=0) {
  let mask = tap | (drag ? 1 : 0);
  for (const item of buttons.values()) mask |= item.mask;
  if (online && bridge) bridge.mouse(mask,x,y,scroll);
}
function relative(x,y) {
  dx += x * config.speed; dy += y * config.speed;
  let sx = Math.trunc(dx), sy = Math.trunc(dy);
  dx -= sx; dy -= sy;
  while (sx || sy) {
    const mx = Math.min(127,Math.max(-127,sx)), my = Math.min(127,Math.max(-127,sy));
    mouse(mx,my);
    sx -= mx; sy -= my;
  }
}
function scroll(delta) {
  wheel += delta * (config.invert ? 1 : -1) / 22;
  const amount = Math.trunc(wheel);
  if (amount) { mouse(0,0,amount); wheel -= amount; }
}
function showTouch(e) {
  const rect = pad.getBoundingClientRect();
  $('touch').style.left = (e.clientX-rect.left)+'px';
  $('touch').style.top = (e.clientY-rect.top)+'px';
  pad.classList.add('active');
}
pad.onpointerdown = e => {
  e.preventDefault();
  pad.setPointerCapture(e.pointerId);
  hint();
  for (const k of held.values()) k.used = true;
  if (!touches.size) {
    moved = multi = false; dx = dy = wheel = 0; startTime = performance.now();
    holdTimer = setTimeout(() => {
      if (!moved && !multi && touches.size && !buttons.size) { drag = true; mouse(); pulse(); }
    }, 420);
  } else {
    multi = true;
    if (touches.size > 1 || drag) moved = true;
    clearTimeout(holdTimer);
  }
  touches.set(e.pointerId,{x:e.clientX,y:e.clientY,startX:e.clientX,startY:e.clientY});
  showTouch(e);
};
pad.onpointermove = e => {
  const p = touches.get(e.pointerId);
  if (!p) return;
  showTouch(e);
  if (!moved && Math.hypot(e.clientX-p.startX,e.clientY-p.startY) < 3 && !drag) return;
  moved = true;
  clearTimeout(holdTimer);
  if (!multi) relative(e.clientX-p.x,e.clientY-p.y);
  else if (touches.size===2) scroll((e.clientY-p.y)/2);
  p.x=e.clientX; p.y=e.clientY;
};
function liftTouch(e, cancel) {
  if (!touches.delete(e.pointerId)) return;
  if (cancel) moved = true;
  if (touches.size) return;
  clearTimeout(holdTimer);
  pad.classList.remove('active');
  if (drag) { drag=false; mouse(); }
  else if (!moved && !buttons.size && performance.now()-startTime<350) {
    mouse(0,0,0,multi ? 2 : 1); mouse(); pulse();
  }
  armed.clear(); snapshot();
}
pad.onpointerup = e => liftTouch(e,false);
pad.onpointercancel = pad.onlostpointercapture = e => liftTouch(e,true);
for (const button of document.querySelectorAll('[data-button]')) {
  const mask=Number(button.dataset.button);
  button.onpointerdown = e => {
    e.preventDefault();
    hint(); pulse();
    for (const k of held.values()) k.used=true;
    button.setPointerCapture(e.pointerId);
    buttons.set(e.pointerId,{mask:mask===4?0:mask,y:e.clientY,scrolled:false});
    if (mask===4) wheel=0;
    button.classList.add('held');
    mouse();
  };
  button.onpointermove = e => {
    const state=buttons.get(e.pointerId);
    if (!state || mask!==4 || Math.abs(e.clientY-state.y)<3) return;
    scroll(e.clientY-state.y);
    state.scrolled=true; state.y=e.clientY;
  };
  button.onpointerup = button.onlostpointercapture = button.onpointercancel = e => {
    const state=buttons.get(e.pointerId);
    if (!state) return;
    buttons.delete(e.pointerId);
    button.classList.remove('held');
    if (mask===4 && e.type==='pointerup' && !state.scrolled) mouse(0,0,0,4);
    mouse();
    if (!buttons.size) {armed.clear(); snapshot();}
  };
}
window.clearInput = function() {
  clearTimeout(holdTimer);
  drag=false; moved=true;
  touches.clear(); buttons.clear(); held.clear(); armed.clear();
  pad.classList.remove('active');
  document.querySelectorAll('#buttons .held').forEach(n=>n.classList.remove('held'));
  snapshot(); mouse();
};
window.addEventListener('blur',clearInput);
document.addEventListener('visibilitychange',()=>{if(document.hidden)clearInput();});
window.addEventListener('contextmenu',e=>e.preventDefault());
function setLayout(layout) {
  clearInput();
  config.layout = layout;
  document.body.dataset.layout=layout;
  document.querySelectorAll('nav button').forEach(b=>b.setAttribute('aria-pressed',b.dataset.layout===layout));
  save();
}
document.querySelectorAll('nav button').forEach(b=>b.onclick=()=>setLayout(b.dataset.layout));
setLayout(config.layout);
for (const id of ['sticky','vibrate','invert']) {
  $(id).checked=config[id];
  $(id).onchange=()=>{config[id]=$(id).checked;save();};
}
$('speed').value=config.speed;
$('speed').oninput=()=>{
  config.speed=Number($('speed').value);
  $('amount').textContent=config.speed.toFixed(1)+'×';save();
};
$('speed').oninput();

function renderDevices() {
  if (!lastState) return;
  const [connected,name,detail,devices,chosen,permitted,pending]=lastState;
  $('result').textContent=(connected ? '已连接 · '+name+' · ' : '') + detail;
  $('permit').hidden=permitted;
  $('forget').hidden=connected || pending || !chosen;
  $('stop').hidden=!(connected||pending||chosen);
  $('stop').textContent=connected?'断开连接':'取消连接';
  $('devices').textContent='';
  for (const [address,alias] of devices) {
    const b=document.createElement('button'), small=document.createElement('small');
    b.textContent=alias;
    small.textContent=(chosen===address && connected ? '已连接 · ' : '')+address.slice(-5);
    b.append(small);
    b.onclick=()=>{ if (connected && chosen===address) $('overlay').hidden=true; else if(bridge)bridge.choose(address); };
    $('devices').append(b);
  }
  if (permitted && !devices.length && !detail) $('result').textContent='暂无已配对设备';
}
window.radioState = state => {
  const justConnected=!online && state[0];
  online=state[0];
  lastState=state;
  $('name').textContent=state[1]==='未连接'?'连接设备':state[1];
  $('link').classList.toggle('online',online);
  if (!online && (held.size || armed.size || touches.size || buttons.size)) clearInput();
  if (justConnected) { $('overlay').hidden=true; notice('已加密连接 · 仅控制远程电脑'); }
  renderDevices();
};
function openSheet(pair) {
  clearInput();
  $('notice').hidden=true;
  $('overlay').hidden=false;
  $('pair').hidden=!pair;
  $('preferences').hidden=pair;
  $('title').textContent=pair?'连接设备':'偏好设置';
  if (pair) {
    renderDevices();
    act('devices');
  }
}
$('link').onclick=()=>openSheet(true);
$('options').onclick=()=>openSheet(false);
$('close').onclick=()=>$('overlay').hidden=true;
$('overlay').onclick=e=>{if(e.target===$('overlay'))$('overlay').hidden=true;};
$('forget').onclick=()=>act('forget');
$('stop').onclick=()=>act('disconnect');
$('system').onclick=()=>act('settings');
$('permit').onclick=$('refresh').onclick=()=>act('devices');
radioState([false,'未连接','',[],'',false,false]);
if (bridge) bridge.ready();
