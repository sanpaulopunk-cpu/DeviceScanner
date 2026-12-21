'use strict';
const $=id=>document.getElementById(id), E=escapeHTML;
const bridge=window.webkit?.messageHandlers?.device;
const key='ds.ios.1';
let db, page='home', filter='all',query='', panel=null, old=null, timer, videoStream=null;
let sheet=$('sheet'), handlers=new Map(), nextId=0, modalKeys=new Set(), creating=false;
const currentSite=()=>db.sites.find(s=>s.id===db.site);
const current=()=>currentSite()?.tables.find(t=>t.id===db.table);
const title=t=>(t.kind?t.kind+' ':'')+t.name;
const place=t=>[t.section?'Секция '+t.section:'',t.floor?'Этаж '+t.floor:''].filter(Boolean).join(' · ')||'Таблица ППК/КС';
const keys=()=>({site:db.site,table:db.table});
function notify(message){
  clearTimeout(timer);
  if(sheet.open){$('err').textContent=message;sheet.scrollTop=0;return;}
  $('toast').textContent=message;$('toast').style.display='block';
  timer=setTimeout(()=>$('toast').style.display='none',4100);
}
function attempt(fn){try{Promise.resolve(fn()).catch(e=>notify(e.message));}catch(e){notify(e.message);}}
function tag(fn){
  const id=String(++nextId); handlers.set(id,fn);if(creating)modalKeys.add(id);return ' data-go="'+id+'"';
}
function btn(icon,label,fn,cls='btn'){
 return '<button class="'+cls+'" type="button"'+tag(fn)+'>'+(icon?ico(icon):'')+E(label)+'</button>';
}
const ib=(icon,label,fn)=>'<button type="button" class="icon" aria-label="'+E(label)+'"'+tag(fn)+'>'+ico(icon)+'</button>';
function row(icon,name,sub,fn,color='',extra=''){
 return '<button type="button" class="row"'+tag(fn)+'><span class="tile '+color+'">'+ico(icon)+'</span><span class="grow"><b>'+E(name)+'</b>'+(sub?'<span class="sub">'+E(sub)+'</span>':'')+'</span>'+extra+ico('forward')+'</button>';
}
const box=body=>'<div class="box">'+body+'</div>';
const heading=(t,extra='')=>'<div class="heading"><h2>'+E(t)+'</h2>'+extra+'</div>';
const bar=(left,right='')=>'<div class="bar">'+left+'<div class="flex">'+right+'</div></div>';
const gap='<div class="spacer"></div>';
const inp=(id,name,value='',extra='')=>'<label>'+E(name)+'<input id="'+id+'" value="'+E(value)+'" autocomplete="off" '+extra+'></label>';
const val=id=>$(id).value.trim();
const empty=(n,s,ic='folder')=>'<div class="empty">'+ico(ic)+'<b>'+E(n)+'</b><p>'+E(s)+'</p></div>';
const opt=(value,text,yes=false)=>'<option value="'+E(value)+'"'+(yes?' selected':'')+'>'+E(text)+'</option>';
function select(id,name,body){return '<label>'+E(name)+'<select id="'+id+'">'+body+'</select></label>';}
function stopScan(){videoStream?.getTracks().forEach(t=>t.stop());videoStream=null;}
let dismissSheet=closeSheet;
function closeSheet(){
 dismissSheet=closeSheet;
 $('printOnly').innerHTML='';$('pageLabelStyle').textContent='';
 stopScan();sheet.close();sheet.innerHTML='';
 modalKeys.forEach(id=>handlers.delete(id));modalKeys.clear();
}
function show(name,body,setup,onDismiss=closeSheet){
 closeSheet();dismissSheet=onDismiss;$('toast').style.display='none';creating=true;
 try{sheet.innerHTML=bar('<h2 id="st">'+E(name)+'</h2>',ib('close',onDismiss===closeSheet?'Закрыть':'Отмена',onDismiss))+
 '<div class="body"><div id="err" role="alert"></div><div class="stack">'+body()+'</div></div>';}finally{creating=false;}
 sheet.showModal();sheet.scrollTop=0;if(setup)setup();
}
sheet.oncancel=e=>{e.preventDefault();dismissSheet();};
sheet.addEventListener('click',e=>{if(e.target===sheet&&e.clientY<sheet.getBoundingClientRect().top)dismissSheet();});
document.addEventListener('click',e=>{const b=e.target.closest('[data-go]');if(!saving&&b&&handlers.has(b.dataset.go))attempt(handlers.get(b.dataset.go));});
async function persist(){
 if(account&&!db.installation)db.installation=uid();
 const message=JSON.stringify(db);
 requireThat(message.length<4000000,'Хранилище заполнено. Экспортируйте архив.');
 if(bridge)await bridge.postMessage({op:'save',value:message,...identity()});else localStorage.setItem(workspaceKey(),message);
 if(account)syncLater();
}
let saving=false;
async function change(fn,target=page,message='Сохранено',undo=true){
 if(saving)return;
 saving=true;
 const before=JSON.stringify(db);
 try{fn();await persist();}catch(e){if(JSON.stringify(db)!==before){db=JSON.parse(before);closeSheet();render();}notify(e.message||'Запись не удалась');return;} finally{saving=false;}
 if(undo)old=before;
 closeSheet();go(target);if(message)notify(message);
}
function pick(s,t){
 db.site=s?.id||'';db.table=t?.id||'';
}
function go(to){
 closeSheet();$('toast').style.display='none';filter='all';query='';page=to;render();window.scrollTo(0,0);
}
function start(value){
 
 try{
  const saved=bridge?value:localStorage.getItem(workspaceKey());
  db=saved?JSON.parse(saved):account?{schema:1,sites:[],site:'',table:'',theme:'auto'}:fresh();
  requireThat(db?.schema===1 && Array.isArray(db.sites),'Формат хранилища не поддерживается.');
 }catch(e){$('main').innerHTML=empty('Хранилище недоступно','Проверьте разрешение на локальное хранение. Данные не перезаписаны.','warn');return;}
 render();
}
function render(){
 handlers.clear();
 const isDark=db.theme==='dark'||(db.theme==='auto'&&matchMedia('(prefers-color-scheme: dark)').matches);
 document.documentElement.dataset.theme=isDark?'dark':'light';
 if(!current() && page==='table')page='home';
 $('main').innerHTML=({home:home,table:inventory,check:review,tools:toolsView})[page]();
 $('nav').innerHTML=[['home','Объекты'],['table','Таблица'],['check','Проверка'],['tools','Ещё']].map(([p,n])=>
 '<button '+(p===page?'aria-current="page"':'')+tag(()=>p==='table'&&!current()?newTable():go(p))+'>'+ico(p==='tools'?'more':p)+n+'</button>').join('');
 if(page==='table'){
  $('query').oninput=e=>{query=e.target.value;updateList();};
  updateList();
 }
}
function home(){
 const s=currentSite(),t=current();
 let top=bar('<div class="brand flex"><img width="32" height="32" alt="" src="data:image/webp;base64,/*PRIME_LOGO*/">PRIME ПНР</div>',ib('print','Настройки печати',printMenu)+ib('upload','Импортировать',chooseFile)+ib('plus','Добавить',addMenu));
 if(account)top+=btn('folder','Сервер ПНР · '+account.login,serverMenu,'btn soft')+gap;
 if(!s)return top+empty('Создайте первый объект','Добавьте дом или откройте таблицу с Android.')+btn('plus','Новый объект',newSite,'btn primary')+gap+btn('upload','Открыть файл',chooseFile);
 const hero=t?summary(t):null;
 top+='<div class="flex spread"><button class="pick"'+tag(siteList)+'><h1>'+E(s.name)+'</h1>'+ico('down')+'</button>'+(s.demo?'<span class="pill blue">Демо</span>':'')+'</div>';
 if(t)top+='<section class="hero">'+skyline()+'<div class="caption">В работе</div><button class="pick"'+tag(()=>go('table'))+'><h2>'+E(title(t))+'</h2>'+ico('forward')+'</button><div class="sub">'+E(place(t))+'</div>'+
 '<div class="flex spread text"><span>С HEX · '+hero.ready+' из '+hero.total+'</span><span>'+hero.percent+'%</span></div><div class="progress"><i style="width:'+hero.percent+'%"></i></div>'+
 '<div class="controls">'+btn('scan','Сканировать',scan,'')+'<button aria-label="Ввести вручную" class="manual"'+tag(()=>editor())+'>'+ico('edit')+'</button></div></section>';
 top+=heading('Приборы'+(s.tables.length?' · '+s.tables.length:''),btn('plus','Добавить',newTable,'link'));
 top+=box(s.tables.length?s.tables.map(a=>{
  const z=summary(a);
  return row(a.kind==='КС'?'hub':'panel',title(a),place(a),()=>change(()=>pick(s,a),'table','',false),z.percent===100?'green':'','<div class="right"><strong>'+z.ready+' / '+z.total+'</strong><div class="sub" style="color:'+(z.pending?'var(--amber)':z.percent===100?'var(--mint)':'var(--muted)')+'">'+(z.pending?'Без HEX · '+z.pending:z.percent===100?'Заполнено':z.total?'Свободно · '+z.empty:'Нет слотов')+'</div></div>');
 }).join(''):empty('Пока нет приборов','Добавьте ППК, КС или создайте сразу несколько этажей.','panel'));
 return top+gap+btn('magic','Мастер этажей',wizard)+btn('folder','Все объекты',siteList,'btn link')+(s.demo?'<p class="note">Учебный объект с вымышленными данными. Для работы создайте свой объект или импортируйте таблицу.</p>':'');
}
function addMenu(){show('Добавить',()=>box(row('home','Новый объект','ЖК или дом',newSite)+row('panel','Новый прибор','ППК или КС',newTable)+row('magic','Мастер этажей','Таблицы и группы квартир',wizard)+row('upload','Импортировать','JSON, CSV или ZIP',chooseFile)));}
function siteList(){
 show('Объекты',()=>box(db.sites.map(s=>row('home',s.name,(s.demo?'Демо · ':'')+s.tables.length+' табл.',()=>change(()=>pick(s,s.tables.find(x=>x.id===db.table)||s.tables[0]),'home','',false),s===currentSite()?'green':'')).join(''))+btn('plus','Новый объект',newSite,'btn primary'));
}
function newSite(){
 show('Новый объект',()=>inp('name','ЖК или дом','','placeholder="Название объекта" maxlength="70"')+btn('plus','Создать',()=>{
  const s=site(val('name'));
  requireThat(!db.sites.some(a=>a.name===s.name),'Такой объект уже есть.');
  change(()=>{db.sites.push(s);pick(s);},'home','Объект создан');
 },'btn primary'));
}
function newTable(){
 const s=currentSite();if(!s)return newSite();
 show('Новый прибор',()=>'<p>'+E(s.name)+'</p>'+select('kind','Тип прибора',opt('ППК','ППК')+opt('КС','КС'))+inp('name','Название таблицы','','placeholder="Например, 1.3"')+
 '<div class="grid">'+inp('sec','Секция','1')+inp('fl','Этаж','1')+'</div>'+inp('count','Сколько слотов запланировать','0','inputmode="numeric"')+
 btn('plus','Создать таблицу',()=>{
  const sec=field(val('sec'),25),fl=field(val('fl'),12);const t=table(val('name')||sec+'.'+fl,sec,fl);t.kind=val('kind');
  requireThat(s.tables.length<250 && !s.tables.some(a=>a.name===t.name),'Это имя уже занято или в объекте 250 таблиц.');
  t.rows=Array.from({length:number(val('count'),0,250)},(_,i)=>blank(i+1));
  change(()=>{s.tables.push(t);pick(s,t);},'table','Таблица создана');
 },'btn primary'));
}
function metrics(values){return '<div class="metrics">'+values.map(([n,l])=>'<div><b>'+n+'</b>'+E(l)+'</div>').join('')+'</div>';}
function inventory(){
 const t=current();
 return bar(btn('back','Объекты',()=>go('home'),'back'),ib('group','Группы',groupsDialog)+ib('share','Экспорт',exportsDialog)+ib('more','Действия',tableMenu))+
 '<h1>'+E(title(t))+'</h1><p>'+E(currentSite().name)+' · '+E(place(t))+'</p><div class="usoActions">'+btn('refresh','Обновить HEX · '+hexQueue(t,currentSite().demo).count,refreshHex,'btn soft hexAction')+btn('panel','Залить УСО',usoMenu,'btn soft hexAction')+'</div><div class="search">'+ico('search')+'<input type="search" id="query" value="'+E(query)+'" placeholder="Слот, тип, группа, HEX или номер" aria-label="Поиск"></div><div class="chips" id="filters"></div><div id="list"></div><div style="height:50px"></div>'+btn('scan','Сканировать',scan,'btn primary fab');
}
let listKeys=[];
function updateList(){
 for(const k of listKeys)handlers.delete(k);
 let oldKey=nextId;
 const t=current(),z=summary(t),needle=query.trim().toLowerCase();
 $('filters').innerHTML=[['all','Все',z.total],['pending','Без HEX',z.pending],['empty','Свободно',z.empty],['ready','С HEX',z.ready]].map(([k,l,n])=>'<button class="'+(k===filter?'on':'')+'"'+tag(()=>{filter=k;updateList();})+'>'+l+' <i>'+n+'</i></button>').join('');
 const results=t.rows.filter(r=>(filter==='all'||stateOf(r)===filter)&&[r.n,r.type,r.sn,r.hex,groupName(t,r.g)].join(' ').toLowerCase().includes(needle));
 $('list').innerHTML=box(results.length?results.map(r=>{
  const state=stateOf(r);
  return '<button class="row slot"'+tag(()=>editor(r))+'><span class="tile '+(state==='empty'?'gray':'')+'">'+r.n+'</span><span class="grow"><b>'+E(r.type|| (bound(r)?'Без типа':'Свободно'))+'</b><span class="sub">'+E(groupName(t,r.g))+'</span></span>'+
    (r.hex?'<span class="mini">'+E(r.hex)+'</span>':state==='pending'?'<span class="pill pending">Без HEX</span>':'')+ico('forward')+'</button>';
 }).join(''):empty('Нет строк',t.rows.length?'Смените фильтр или уточните запрос.':'Заполните первый слот вручную или сканером.','table'))+btn('edit','Ввести вручную',()=>editor(),'btn link');
 listKeys=Array.from({length:nextId-oldKey},(_,i)=>String(oldKey+i+1));
}

function tableMenu(){
 show('Действия с таблицей',()=>box(row('panel','Залить УСО','ППК / КС по Wi-Fi или проба без прибора',usoMenu)+row('refresh','Обновить HEX','По заводским номерам в таблице',refreshHex)+row('edit','Ввести вручную','Серийный номер или HEX',()=>editor())+row('group','Группы','Просмотр и добавление',groupsDialog)+row('bluetooth','Bluetooth-принтер','Найти и подключить B3S',()=>printerMenu())+row('print','Настройки печати','Состав этикетки и выбор слота',printMenu)+row('edit','Переименовать','Название таблицы',()=>rename(false))+row('share','Экспорт','JSON, XLSX и ZIP',exportsDialog))+btn('bin','Удалить таблицу',()=>remove(false),'btn danger'));
}
function rename(isSite){
 const obj=isSite?currentSite():current();
 show('Переименовать',()=>inp('newName','Название',obj.name)+btn('tick','Сохранить',()=>{
  const name=field(val('newName'));requireThat(!(isSite?db.sites:currentSite().tables).some(x=>x!==obj&&x.name===name),'Название уже используется.');
  change(()=>obj.name=name);
 },'btn primary'));
}
function confirmAction(question,note,action,label='Удалить',cancel=closeSheet){
 show(question,()=>'<p>'+E(note)+'</p>'+btn('',label,action,'btn danger')+btn('','Отмена',cancel,'btn soft'),undefined,cancel);
}
function remove(isSite){
 const s=currentSite(),t=current();
 confirmAction('Удалить «'+(isSite?s.name:t.name)+'»?',isSite?'Будут удалены все таблицы этого объекта.':'Все привязки этой таблицы будут удалены.',()=>change(()=>{
  if(isSite){db.sites=db.sites.filter(x=>x!==s);pick(db.sites[0],db.sites[0]?.tables[0]);}
  else {s.tables=s.tables.filter(x=>x!==t);pick(s,s.tables[0]);}
 },'home','Удалено. Отменить можно в «Ещё».'));
}
function groupsDialog(){
 const t=current();if(!t)return newTable();
 show('Группы',()=>box(t.groups.map(g=>row('group',g.n+' · '+g.name,(g.dynamic?'Квартирная':'Общая')+' · слоты '+(slotText(t.rows.filter(x=>x.g===g.n).map(x=>x.n))||'не выбраны'),()=>editGroup(g))).join('')||empty('Нет групп','Добавьте группу для распределения слотов.','group'))+btn('plus','Новая группа',()=>editGroup(),'btn primary'));
}
function editGroup(g){
 const t=current();
 show(g?'Изменить группу':'Новая группа',()=>inp('groupname','Название',g?.name)+select('gtype','Тип',opt('T','Общая')+opt('D','Квартирная',g?.dynamic))+btn('tick','Сохранить',()=>{
  const n=g?.n||Array.from({length:32},(_,i)=>i+1).find(i=>!t.groups.some(x=>x.n===i));
  requireThat(n,'В таблице уже есть 32 группы.');
  const data={n,name:field(val('groupname')),dynamic:val('gtype')==='D'};
  change(()=>g?Object.assign(g,data):t.groups.push(data),'table');
 },'btn primary'));
}
function editor(r=null,code=''){
 const t=current();if(!t)return newTable();
 const slot=r?.n||suggestedSlot(t);
 requireThat(slot,'Все слоты заняты.');
 const g=r?.g??t.rows.find(x=>x.n===slot)?.g??0;
 const sn=code||r?.sn||'';
 const groupItems=opt(0,'Без группы',!g)+t.groups.map(x=>opt(x.n,x.n+' · '+x.name,g===x.n)).join('')+(g&&!t.groups.some(x=>x.n===g)?opt(g,'Группа '+g+' (вне списка)',true):'');
 const input=()=>({n:val('n'),type:val('type'),sn:val('sn'),hex:val('hex'),g:val('group')});
 show(bound(r||{})?'Слот '+slot:'Привязка УСО',()=>'<p>'+E(currentSite().name)+' · '+E(title(t))+'</p>'+
  inp('sn','Серийный номер',sn,'inputmode="numeric" placeholder="16 цифр"')+
  '<div class="grid">'+inp('n','Слот',slot,'inputmode="numeric"')+inp('type','Тип',r?.type||identify(sn),'placeholder="Тип УСО"')+'</div>'+
  select('group','Группа',groupItems)+inp('hex','HEX устройства',r?.hex,'placeholder="Можно заполнить позже" autocapitalize="characters"')+
  (btn('refresh','Запросить HEX у Rubetek',lookup,'btn soft')+'<p>'+E(hexMode())+' · Номер будет отправлен на devices.rubetek.com.</p><div id="hexHelp" class="stack"></div>')+
  '<div id="amr"></div><p id="reason"></p>'+btn('tick','Сохранить',()=>{
    const data=input();if(data.type==='АМР'&&!r?.block&&!bound(r||{}))requireThat(data.sn && model(getSN(data.sn))===62,'Укажите серийный номер АМР-4.');
    if(r?.type==='АМР'&&r.block&&!r.hex&&data.hex&&t.rows.some(x=>x.block===r.block&&x.n!==r.n)){
      requireThat(data.sn===r.sn && data.type===r.type && +data.n===r.n && +data.g===r.g,'Сначала сохраните базовый HEX отдельно от других изменений.');
      const proposed=resolveBlock(t,r,data.hex);
      show('Проверка HEX блока',()=>'<p>Проверьте адреса всех частей до сохранения.</p>'+box(proposed.map(v=>'<div class="boxrow"><b>№ '+v.n+' · '+E(v.type)+'</b><span class="grow right mini">'+v.hex+'</span></div>').join(''))+btn('tick','Подтвердить адреса',()=>change(()=>{t.rows=t.rows.map(x=>proposed.find(y=>y.n===x.n)||x);},'table'),'btn primary'));
      return;
    }
    change(()=>editRow(t,data,r?.n||0),'table','Сохранено · слот '+data.n);
  },'btn primary')+(r&&bound(r)?btn('bin','Очистить слот',()=>confirmAction('Очистить слот '+slot+'?','Привязка будет удалена. Номер слота и группа сохранятся.',()=>change(()=>Object.assign(r,blank(slot,r.g)),'table','Слот очищен'),'Очистить'),'btn danger'):''),
 ()=>{
  function explain(){
    const num=val('sn'),known=identify(num);
    $('reason').textContent=val('hex')?'Проверьте номер слота и группу.':'Без HEX привязка будет видна в фильтре «Без HEX».';
    if(num.length===16&&!known)$('reason').textContent='Тип не найден в справочнике. Укажите его вручную.';
    $('amr').innerHTML=(num.length===16&&model(num)===62&&!bound(r||{}))?btn('group','Выбрать части АМР-4',()=>amrDialog(t,input()),'btn soft'):'';
  }
  $('sn').oninput=()=>{$('hexHelp').innerHTML='';if(/^https?:/i.test(val('sn'))){try{$('sn').value=getSN(val('sn'));}catch{}}if(val('sn')!==sn)$('hex').value='';$('type').value=val('sn').length===16?identify(val('sn')):'';explain();};
  $('hex').oninput=explain;
  $('n').onchange=()=>{const a=t.rows.find(x=>x.n===Number(val('n')));if(!a||!bound(a))$('group').value=String(a?.g||0);};
  explain();
 });
}
function amrDialog(t,data) {
 const sn=getSN(data.sn), hex=hexValue(data.hex);
 
 const plan=()=>amrPlan(t,sn,hex,data.n,AMR.map(x=>x[1]).filter(i=>$('part'+i).checked),Number(data.g));
 show('АМР-4 · выбор частей',()=>'<p>Базовый HEX '+(E(hex)||'не заполнен')+'. Занятые слоты пропускаются. Проверяйте номера и группы по проекту.</p><div>'+
 AMR.map(([name,i])=>'<label class="opt"><input type="checkbox" id="part'+i+'" checked '+(!i?'disabled':'')+'>'+name+'<span class="grow right sub" id="res'+i+'"></span></label>').join('')+
 '</div><p id="parts"></p>'+btn('tick','Сохранить выбранные части',()=>{
  const list=plan();change(()=>{t.rows=t.rows.filter(r=>!list.some(z=>z.n===r.n)).concat(list).sort((a,b)=>a.n-b.n);},'table','Сохранено · '+list.length);
 },'btn primary'),()=>{
   function draw(){
    AMR.forEach(([,i])=>$('res'+i).textContent='');
    try{const list=plan();list.forEach(r=>{$('res'+AMR.find(a=>a[0]===r.type)[1]).textContent='№ '+r.n+' · '+r.hex+' · гр. '+r.g;});$('parts').textContent='Выбрано · '+list.length;}
    catch(e){$('parts').textContent=e.message;}
   }
   sheet.querySelectorAll('input').forEach(x=>x.onchange=draw);draw();
 });
}
function scanned(code){
 try{editor(null,getSN(code));}catch(e){notify(e.message);}
}
async function scan(){
 if(!current())return newTable();
 if(bridge){bridge.postMessage({op:'scan'}).catch(e=>notify(e.message));return;}
 if(!window.BarcodeDetector||!navigator.mediaDevices?.getUserMedia){
  show('Сканер',()=>'<p>В этом браузере распознавание кодов недоступно. В проекте iOS сканер использует камеру iPhone.</p>'+btn('edit','Ввести вручную',()=>editor(),'btn primary'));return;
 }
 show('Сканер',()=>'<video id="preview" autoplay muted playsinline></video><p>Наведите камеру на код устройства.</p>'+btn('edit','Ввести вручную',()=>editor(),'btn soft'));
 const video=$('preview'), reader=new BarcodeDetector();
 try{
  const s=await navigator.mediaDevices.getUserMedia({video:{facingMode:{ideal:'environment'}}});
  if(!video.isConnected){s.getTracks().forEach(t=>t.stop());return;}
  video.srcObject=videoStream=s;
  await video.play();
  while(video.isConnected){
   const codes=await reader.detect(video);
   if(codes.length&&video.isConnected){closeSheet();scanned(codes[0].rawValue);return;}
   await new Promise(resolve=>setTimeout(resolve,160));
  }
 }catch{if(video.isConnected)notify('Камера недоступна. Разрешите доступ или введите номер вручную.');}
}
function review(){
 const t=current(),w=t?issues(t):[],m=t?summary(t):null;
 let body=bar('<h1>Проверка</h1>',ib('upload','Импортировать',chooseFile));
 if(t)body+='<p>'+E(currentSite().name)+' · '+E(title(t))+'</p>'+metrics([[m.ready,'С HEX'],[m.pending,'Без HEX'],[m.empty,'Свободно']])+heading('Требуют внимания · '+w.length)+box(w.map(z=>row('warn','№ '+z.n+' · '+z.body,z.note,()=>editor(t.rows.find(x=>x.n===z.n)),'gray')).join('')||empty('Замечаний нет','Проверены HEX, группы и типы заполненных строк.','tick'));
 body+=heading('Файл ППК / КС')+btn('upload',panel?'Заменить конфигурацию':'Сравнить с конфигурацией',chooseFile,'btn soft');
 if(!panel)return body+'<p class="note">Выберите JSON Rubetek. Просмотр локальный, без подключения к прибору. Пароли и ключи из файла не сохраняются.</p>';
 const matches=panel.entries.filter(x=>x.hex&&t?.rows.some(r=>hkey(r.hex)===hkey(x.hex))).length;
 return body+gap+'<h2>'+E(panel.name)+'</h2><p>'+E(panel.version)+' · '+panel.groups+' групп · '+panel.capacity+' позиций</p>'+
 metrics([[panel.entries.length,'Записей'],[panel.attachments,'Вложений'],[panel.nested,'Внутри УСО']])+
 '<p class="note">'+(t?'Общих HEX с текущей таблицей · '+matches+'. ':'')+'Показаны индексы rf.dev от нуля. Исходные настройки остаются в файле.</p>'+gap+
 box(panel.entries.map(x=>{
 const hit=t?.rows.find(r=>x.hex&&hkey(r.hex)===hkey(x.hex));
 return '<div class="boxrow"><span class="tile gray">'+x.i+'</span><div class="grow"><b>'+E(x.name||'Без имени')+'</b><p>Тип '+E(x.type)+' · гр. '+E(x.g)+(x.attachment?' · вложение':'')+(x.children?' + '+x.children:'')+'</p>'+(hit?'<span class="pill ready">HEX · слот '+hit.n+'</span>':'')+'</div><span class="mini">'+E(x.hex)+'</span></div>';
 }).join('')||empty('Нет привязок','В файле нет заполненных позиций.'))+gap+btn('close','Закрыть выгрузку',()=>{panel=null;go('check');});
}
function toolsView(){
 const s=currentSite(),t=current();
 return bar('<h1>Ещё</h1>')+box(row('folder','Сервер ПНР',account?account.login+' · '+account.note:'Вход и копии таблиц',serverMenu)+row('upload','Импортировать файл','Таблица, архив или настройки прибора',chooseFile)+(t?row('share','Экспорт','JSON, XLSX, ZIP',exportsDialog):'')+row('bluetooth','Bluetooth-принтер','Найти и подключить B3S',()=>printerMenu())+row('print','Настройки печати','Состав этикетки, QR и печать',printMenu)+row('moon','Оформление',({auto:'Как в системе',light:'Светлое',dark:'Тёмное'})[db.theme],appearance))+
 heading('Управление')+box((old?row('refresh','Отменить изменение','Вернуться на один шаг',()=>change(()=>{db=JSON.parse(old);old=null;},'home','Изменение отменено',false)):'')+row('home','Выбрать объект','Все дома',siteList)+(s?row('edit','Переименовать объект',s.name,()=>rename(true))+row('bin','Удалить объект',s.name,()=>remove(true)):'')+(!db.sites.some(x=>x.demo)?row('plus','Добавить демо','Учебные таблицы',()=>change(()=>{const demo=fresh().sites[0];demo.name=uniqueName(demo.name,db.sites);db.sites.push(demo);pick(demo,demo.tables[0]);},'home')):''))+
 heading('О приложении')+'<p>PRIME ПНР · '+(bridge?'iOS':'браузер')+' · 0.5.0</p><p class="note">Таблицы сохраняются локально. Делайте резервные копии в ZIP. Проверка файлов доступна без сети. В таблице доступна пробная заливка УСО и подключение к ППК/КС по Wi-Fi.</p>';
}
function appearance(){
 show('Оформление',()=>box([['auto','Как в системе'],['light','Светлое'],['dark','Тёмное']].map(([id,name])=>row(db.theme===id?'tick':'moon',name,'',()=>change(()=>db.theme=id,page,'',false))).join('')));
}
function chooseFile(){closeSheet();$('importer').value='';$('importer').click();}
$('importer').onchange=()=>attempt(async()=>{
 const file=$('importer').files[0];if(!file)return;
 requireThat(file.size<12000000,'Файл больше 12 МБ.');
 let arr;
 if(/\.zip$/i.test(file.name))arr=await readZip(new Uint8Array(await file.arrayBuffer()));
 else{
  let raw=(await file.text()).replace(/^\uFEFF/,'');
  if(/^#(GROUPS|TABLE|DEVICES)/.test(raw))arr=[{jk:currentSite()?.demo?'Импорт':currentSite()?.name,table:{name:file.name.replace(/\.[^.]+$/,''),csv:raw}}];
  else try{arr=[JSON.parse(raw)];}catch{throw Error('Не удалось прочитать JSON. Выберите исходный файл без изменений.');}
 }
 importRecords(arr);
});
function importRecords(arr){
 if(arr.length===1&&Array.isArray(arr[0]?.tables)){
   const root=arr[0];
   arr=root.tables.map(table=>({jk:root.jk,table}));
 }
 if(arr.length===1&&!arr[0]?.table?.csv){panel=panelSummary(arr[0]);go('check');notify('Конфигурация открыта для просмотра');return;}
 const data=arr.map(parseTable);
 requireThat(data.length>0&&data.length<=250,'Нужно от 1 до 250 таблиц.');
 const source=data[0].site;
 requireThat(data.every(x=>x.site===source),'В архиве несколько домов. Импортируйте каждый отдельно.');
 const s=db.sites.find(a=>a.name===source&&!a.demo);
 show('Импорт таблиц',()=>'<p>'+E(source)+' · таблиц '+data.length+'</p>'+
 select('dest','Объект',opt('','Новый · '+uniqueName(source,db.sites))+db.sites.filter(a=>!a.demo).map(a=>opt(a.id,a.name,s===a)).join(''))+
 '<p>Существующие таблицы останутся без изменений. К повторяющимся названиям добавится номер.</p>'+
 btn('upload','Импортировать',()=>{
  const target=db.sites.find(x=>x.id===val('dest'))||site(uniqueName(source,db.sites));
  requireThat(target.tables.length+data.length<=250,'Превышен предел в 250 таблиц на объект.');
  change(()=>{
    if(!db.sites.includes(target))db.sites.push(target);
    for(const x of data){x.t.name=uniqueName(x.t.name,target.tables);target.tables.push(x.t);}
    pick(target,data[0].t);
  },'table','Импортировано · '+data.length);
 },'btn primary'));
}
function safeFile(s){return s.replace(/[\\/:*?"<>|\x00-\x1F]/g,'_').replace(/^\.+/,'')||'DeviceScanner';}
function send(name,bytes){
 const filename=safeFile(name);
 if(bridge){
  let raw='';for(let i=0;i<bytes.length;i+=12000)raw+=String.fromCharCode(...bytes.subarray(i,i+12000));
  bridge.postMessage({op:'share',filename,data:btoa(raw)}).catch(e=>notify(e.message));
 }else{
  const url=URL.createObjectURL(new Blob([bytes],{type:'application/octet-stream'}));
  const a=document.createElement('a');a.download=filename;a.href=url;document.body.append(a);a.click();a.remove();
  setTimeout(()=>URL.revokeObjectURL(url),60000);
 }
 closeSheet();
}
function exportsDialog(){
 const t=current(),s=currentSite(),z=summary(t);
 show('Экспорт',()=>'<p>'+E(s.name)+' · '+E(title(t))+'</p>'+(s.demo?'<div class="hint">Демо содержит вымышленные устройства. Не используйте его для наладки.</div>':'')+box(
 row('file','Таблица JSON','DeviceScanner v2 · все строки',()=>send(t.name+'.json',enc.encode(JSON.stringify(exported(s,t),null,2))))+
 row('table','Excel · XLSX','Только с HEX · '+z.ready+' из '+z.total,()=>send(t.name+'.xlsx',spreadsheet(t)))+
 row('folder','Весь объект · ZIP','Таблиц JSON · '+s.tables.length,()=>send(s.name+'.zip',zipFiles(s.tables.map((a,i)=>[(i+1)+'_'+safeFile(a.name)+'.json',JSON.stringify(exported(s,a))])))))+
 '<p>В XLSX имена сокращаются до 16 символов. Для переноса между телефонами используйте JSON или ZIP. Экспорт таблиц не создаёт прошивку или конфигурацию прибора.</p>');
}
matchMedia('(prefers-color-scheme: dark)').addEventListener('change',()=>{if(db&&db.theme==='auto')document.documentElement.dataset.theme=matchMedia('(prefers-color-scheme: dark)').matches?'dark':'light';});
if(hosted())loginScreen();else if(bridge)bridge.postMessage({op:'load'}).then(start).catch(()=>{ $('main').innerHTML=empty('Не удалось прочитать хранилище','Перезапустите приложение после разблокировки телефона.','warn'); });else start(null);

