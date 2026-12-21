'use strict';
const txt = x => String(x ?? '').trim();
const uid = () => [...crypto.getRandomValues(new Uint32Array(3))].map(x=>x.toString(36)).join('');
function requireThat(ok, msg) { if (!ok) throw Error(msg); }
function field(s, max=80, optional=false) {
  s = txt(s);
  requireThat((optional||s) && s.length<=max && !/[;\x00-\x1f]/.test(s),'Проверьте длину и содержимое поля. Точка с запятой и переносы строк недопустимы.');
  return s;
}
function number(v, lo, hi, title='Значение') {
  const n=Number(v);
  requireThat(txt(v)!=='' && Number.isInteger(n) && n>=lo && n<=hi, title+' должно быть в диапазоне '+lo+'–'+hi+'.');
  return n;
}
function hexValue(s) {
  const v=txt(s).toUpperCase().replace(/^0X/,'');
  requireThat(!v || (/^[0-9A-F]{1,8}$/.test(v) && parseInt(v,16)>0),'HEX должен содержать от 1 до 8 цифр 0–9 или букв A–F и быть больше нуля.');
  return v;
}
const hkey = x => txt(x).toUpperCase().replace(/^0+/,'');
function getSN(raw) {
  let sn=txt(raw);
  if(/^https?:\/\//i.test(sn)) {
    const u=new URL(sn);
    requireThat(u.hostname==='devices.rubetek.com' && /^\/sn\/[0-9]{16}\/?$/.test(u.pathname),'Нужна ссылка Rubetek на серийный номер.');
    sn=u.pathname.split('/')[2];
  }
  requireThat(/^\d{16}$/.test(sn),'Нужно 16 цифр серийного номера.');
  return sn;
}
const model = sn => Number(sn.slice(3,6));
const identify = sn => TYPES[model(sn)] || '';
const bound = r => !!(r.hex || r.sn || r.block || r.type);
const stateOf = r => r.hex?'ready':bound(r)?'pending':'empty';
const groupName = (t,n) => t.groups.find(g=>g.n===n)?.name || (n?'Группа '+n:'Без группы');
const blank = (n,g=0) => ({n,g,type:'',sn:'',hex:'',block:''});
const site = name => ({id:uid(),name:field(name),tables:[]});
function table(name,section='',floor='') {
  return {id:uid(),name:field(name), section:field(section,25,true),floor:field(floor,12,true),groups:[],rows:[]};
}
function uniqueName(base, list) {
  let next=base,i=2;
  while(list.some(x=>x.name.toLowerCase()===next.toLowerCase())) next=base.slice(0,74)+'.'+i++;
  return next;
}
function summary(t) {
  const counts={ready:0,pending:0,empty:0};
  t.rows.forEach(r=>counts[stateOf(r)]++);
  return {...counts,total:t.rows.length,percent:t.rows.length?Math.round(100*counts.ready/t.rows.length):0};
}
function exported(s,t) {
  const lines=['#TABLE;Секция='+t.section+';Этаж='+t.floor,'#GROUPS'];
  t.groups.forEach(g=>lines.push([g.n,g.name,g.dynamic?'Д':'Т'].join(';')));
  lines.push('#DEVICES','№;Тип;Серийный;HEX;№группы;Блок');
  for(const r of t.rows) lines.push([r.n,r.type,r.sn,r.hex,r.g,r.block].join(';'));
  return {app:'DeviceScanner',version:2,jk:s.name,table:{name:t.name,section:t.section,floor:t.floor,...(t.kind?{kind:t.kind}:{}),csv:lines.join('\n')+'\n'}};
}
function parseTable(obj) {
  const a=obj?.table;
  requireThat(a && typeof a.csv==='string' && a.csv.includes('#DEVICES'),'В файле нет таблицы DeviceScanner.');
  const t=table(a.name,a.section,a.floor);
  if(['ППК','КС'].includes(a.kind))t.kind=a.kind;
  let part='',header=false;
  for(const raw of a.csv.replace(/^\uFEFF/,'').split(/\r?\n/)) {
    if (!raw.trim()) continue;
    const p=raw.split(';').map(txt);
    if(p[0]==='#TABLE'){
      if(!t.section && p[1]?.startsWith('Секция='))t.section=field(p[1].slice(7),25,true);
      if(!t.floor && p[2]?.startsWith('Этаж='))t.floor=field(p[2].slice(5),12,true);
      continue;
    }
    if(['#GROUPS','#DEVICES'].includes(p[0])){part=p[0];continue;}
    if(part==='#GROUPS') {
      const n=number(p[0],1,250,'Число группы');
      requireThat(!t.groups.some(g=>g.n===n) && p.length===3,'Повтор номера или неверный формат группы '+n);
      requireThat(['Т','Д'].includes(p[2]),'Неизвестный формат группы.');
      t.groups.push({n,name:field(p[1]),dynamic:p[2]==='Д'});
    } else if (part==='#DEVICES') {
      if(!header){
        requireThat(p.slice(0,5).join(';')==='№;Тип;Серийный;HEX;№группы' && p.length<=6 && (p.length<6||p[5]==='Блок'),'Неизвестные колонки в #DEVICES.');
        header=true;continue;
      }
      requireThat(p.length===5||p.length===6,'Проверьте строку слота '+p[0]);
      const n=number(p[0],1,250,'Число слота');
      requireThat(!t.rows.some(r=>r.n===n),'Два ряда для слота '+n);
      t.rows.push({n,type:field(p[1],80,true),sn:field(p[2],64,true),hex:hexValue(p[3]),g:number(p[4]||0,0,250),block:field(p[5],128,true)});
    } else throw Error('Неизвестный раздел таблицы.');
  }
  requireThat(header,'Отсутствует заголовок #DEVICES.');
  t.rows.sort((a,b)=>a.n-b.n);
  return {site:field(obj.jk||'Импорт'),t};
}
// Read only a narrow projection. Never retain wifi, rf_key or private settings.
function panelSummary(obj) {
  let file=obj;
  if(obj?.$contentType==='json-bundle') {
    const entries=Object.values(obj.$content?.$content||{});
    requireThat(entries.length===1,'Выберите пакет одного прибора.');
    file=entries[0];
  }
  const c=file?.$content||file, dev=c?.rf?.dev||c?.rf?.devices;
  requireThat(Array.isArray(dev)&&dev.length<=1024,'Нужна таблица DeviceScanner или конфигурация Rubetek.');
  const conf=file?.$attachments?.$content?.usoConfig?.$content||{};
  const entries=[];
  let nested=0;
  dev.forEach((v,i)=>{
    if(!v?.serial&&!v?.dev_type)return;
    requireThat(Number.isSafeInteger(v.serial)&&v.serial>=0 && v.serial<=0xffffffff,'Некорректный serial в rf.dev['+i+'].');
    const sub=conf[i], children=Object.keys(sub?.$attachments?.$content||{}).length;
    nested+=children;
    entries.push({i,name:txt(v.name).slice(0,100),hex:v.serial?v.serial.toString(16).toUpperCase():'',type:txt(v.dev_type),g:txt(v.group),attachment:!!sub,children});
  });
  return {name:txt(c.ppk_name)||'ППК / КС',entries,attachments:Object.keys(conf).length,nested,capacity:dev.length,
    groups:Array.isArray(c.rf.groups)?c.rf.groups.length:0,version:Array.isArray(file.$compatible)?file.$compatible.find(x=>typeof x==='string'&&x.startsWith('version'))||'':''};
}
function issues(t) {
  const seen=new Map(),snSeen=new Map(),warn=[];
  for(const r of t.rows) {
    if(!bound(r))continue;
    if(r.sn && snSeen.has(r.sn))warn.push({n:r.n,body:'Повтор серийного номера',note:'Также в слоте '+snSeen.get(r.sn)});
    if(r.sn)snSeen.set(r.sn,r.n);
    if(!r.hex)warn.push({n:r.n,body:'Не указан HEX',note:r.type||'Есть привязка'});
    if(r.hex && seen.has(hkey(r.hex)))warn.push({n:r.n,body:'Повтор HEX',note:'Также в слоте '+seen.get(hkey(r.hex))});
    if(r.hex)seen.set(hkey(r.hex),r.n);
    if(!r.g || !t.groups.some(g=>g.n===r.g))warn.push({n:r.n,body:r.g?'Нет группы в списке':'Группа не указана',note:r.type+' · '+r.hex});
    if(!r.type)warn.push({n:r.n,body:'Не задан тип',note:r.hex});
  }
  return warn;
}
function validateUnique(t,r,ignore=0) {
  const clash=t.rows.find(x=>x.n!==ignore&&((r.hex&&hkey(x.hex)===hkey(r.hex))||(r.sn&&r.sn===x.sn)));
  requireThat(!clash,'Этот HEX или серийный номер уже есть в слоте '+clash?.n+'.');
}
function editRow(t,input,original=0) {
  const n=number(input.n,1,250,'Число слота'),at=t.rows.find(x=>x.n===n);
  requireThat(original===n||!at||!bound(at),'Слот '+n+' занят. Выберите свободный слот.');
  const old=t.rows.find(x=>x.n===original);
  let r={n,g:number(input.g,0,250),type:field(input.type),sn:input.sn?getSN(input.sn):'',hex:hexValue(input.hex),block:old?.block||''};
  requireThat(r.sn||r.hex||r.block,'Нужен серийный номер или HEX.');
  requireThat(!r.sn||![107,294].includes(model(r.sn)),'МПИ и БИ не занимают слоты УСО.');
  if(!r.hex&&r.sn&&!r.block)r.block='OFF-'+Date.now();
  if(old?.block && t.rows.some(x=>x.block===old.block&&x.n!==old.n)){
    requireThat(old.sn===r.sn && old.type===r.type && (!old.hex||old.hex===r.hex),'Это часть блока. Для изменения привязки очистите слот и проверьте блок целиком.');
  }
  validateUnique(t,r,original);
  if(old && old.n!==n)t.rows[t.rows.indexOf(old)]=blank(old.n,old.g);
  if(at)t.rows[t.rows.indexOf(at)]=r;else t.rows.push(r);
  t.rows.sort((a,b)=>a.n-b.n);
}
function amrPlan(t, sn, hex, first, offsets, group) {
  const base=hex?parseInt(hexValue(hex),16):null;
  const block=hex?hexValue(hex):'OFF-'+Date.now();
  requireThat((base===null||base>9) && model(getSN(sn))===62,'Проверьте номер АМР и базовый HEX.');
  let n=number(first,1,250,'Начальный слот');
  return AMR.filter(([,offset])=>!offset||offsets.includes(offset)).map(([type,off])=>{
    while(t.rows.some(r=>r.n===n&&bound(r)))n++;
    requireThat(n<=250,'Для выбранных частей нет места.');
    const at=t.rows.find(r=>r.n===n);
    const r={n:n++,g:at?.g||group,sn:off?'':sn,hex:base===null?'':(base-off).toString(16).toUpperCase(),type,block};
    validateUnique(t,r);return r;
  });
}
function fresh() {
  const s=site('ЖК «Северный»');s.demo=true;
  for(let k=3;k<=5;k++) {
    let t=table('1.'+k,'1',k);
    t.kind=k===4?'КС':'ППК';
    t.groups=['Коридор','Лестница','Холл','кв'+(k*4+1),'кв'+(k*4+2),'кв'+(k*4+3)].map((name,i)=>({n:i+1,name,dynamic:i>2}));
    for(let i=0;i<12;i++){
      let r=blank(i+1,Math.floor(i/2)+1);
      if(k===3?i<10:k===4?i<5:true){
        const m=[225,124,126,19,113,225,225,246,225,126,225,124][i];
        r.sn='990'+String(m).padStart(3,'0')+'00000000'+String(i+k*12).padStart(2,'0');
        r.type=TYPES[m];r.hex=(k===3&&[2,8].includes(i))?'':(0xAB2210+438*k+337*i).toString(16).toUpperCase();
        if(!r.hex)r.block='OFF-DEMO-'+i;
      }
      t.rows.push(r);
    }
    s.tables.push(t);
  }
  return {schema:1,sites:[s],site:s.id,table:s.tables[0].id,theme:'auto'};
}

// Derive pending AMR component addresses only on explicit review and confirmation.
function resolveBlock(t,r,hex){
 const base=parseInt(hexValue(hex),16);
 requireThat(r?.block && r.type==='АМР' && model(getSN(r.sn))===62 && base>9,'Проверьте базу блока.');
 const proposed=t.rows.filter(x=>x.block===r.block).map(x=>{
   const sub=AMR.find(y=>y[0]===x.type);
   requireThat(sub,'Неизвестный тип в составе блока.');
   const v=(base-sub[1]).toString(16).toUpperCase();
   requireThat(!x.hex||hkey(x.hex)===hkey(v),'HEX слота '+x.n+' не совпадает с расчётом.');
   const result={...x,hex:v};
   validateUnique(t,result,x.n);
   return result;
 });
 requireThat(new Set(proposed.map(x=>x.hex)).size===proposed.length,'В блоке повторяются части.');
 return proposed;
}
