'use strict';
let account=null, serverRoot='', backupTimer;
const localApp=()=>usingLocalReader()&&window.location.port==='18744'&&window.location.pathname==='/local';
const hosted=()=>!bridge&&!localApp()&&['http:','https:'].includes(window.location?.protocol);
const workspaceKey=()=>account?key+'.'+account.profile:key;
const identity=()=>account?{profile:account.profile}:{};
async function serverCall(method,body={},who=account){
 const data=JSON.stringify(body),token=who?.token||'';
 let result;
 if(bridge){
   result=JSON.parse(await bridge.postMessage({op:'pnr',root:serverRoot,method,data,token}));
 }else{
   requireThat(hosted(),'Распакуйте сервер ПНР и запустите Start-Windows.cmd.');
   const controller=new AbortController(),timer=setTimeout(()=>controller.abort(),18000);
   try{
     const response=await fetch('/api/'+method,{method:'POST',signal:controller.signal,credentials:'omit',redirect:'error',cache:'no-store',
       headers:{'Content-Type':'application/json','X-DeviceScanner':'1',...(token?{Authorization:'Bearer '+token}:{})},body:data});
     result=await response.json();
     if(response.status===401&&who)who.expired=true;
   }catch{throw Error('Сервер ПНР недоступен. Локальные данные сохранены.');}
   finally{clearTimeout(timer);}
 }
 if(who&&who!==account)throw Error('Сеанс изменился.');
 if(result.error){
   if(who&&/Войдите снова|Доступ закрыт/.test(result.error))who.expired=true;
   throw Error(result.error);
 }
 return result;
}
function authFields(){
 return (bridge?inp('pnrRoot','Адрес сервера',serverRoot,'type="url" placeholder="https://pnr.example.org:18743"'):'')+
 '<label>Логин<input id="pnrName" autocomplete="username" autocapitalize="off" autocorrect="off"></label>'+
 '<label>Пароль<input id="pnrPassword" type="password" autocomplete="current-password"></label>'+
 '<p>Рабочие таблицы этого профиля будут копироваться на сервер. Учебные данные, пароли Wi-Fi и конфигурации приборов в копии не входят.</p>'+
 btn('tick','Войти',loginPNR,'btn primary');
}
function loginScreen(){
 clearTimeout(backupTimer);account=null;panel=null;old=null;db=null;
 closeSheet();handlers.clear();$('nav').innerHTML='';$('nav').style.display='none';
 $('main').innerHTML='<div class="loginPanel"><div class="brand flex">'+ico('scan')+'DeviceScanner</div><h1>Сервер ПНР</h1>'+
  '<div class="stack">'+authFields()+btn('group','Вход администратора',()=>window.location.assign('/admin'),'btn soft')+'</div></div>';
 $('pnrPassword').onkeydown=e=>{if(e.key==='Enter')attempt(loginPNR);};
}
async function loginPNR(){
 if(saving)return;
 const login=val('pnrName'),password=$('pnrPassword').value;
 if(bridge){
   serverRoot=val('pnrRoot').replace(/\/+$/,'');
   requireThat(/^https:\/\/[a-z0-9.-]+(?::\d+)?$/i.test(serverRoot),'Укажите HTTPS-адрес сервера без пути.');
 }
 requireThat(login&&password,'Введите логин и пароль.');
 saving=true;
 try{
   const auth=await serverCall('login',{login,password},null);
   requireThat(/^[a-f0-9]{32}$/.test(auth.profile)&&auth.token,'Проверьте адрес сервера ПНР.');
   const saved=bridge?await bridge.postMessage({op:'load',profile:auth.profile}):null;
   account={...auth,sent:new Map(),busy:false,note:'Копирование включено'};
   $('nav').style.display='';old=null;panel=null;page='home';closeSheet();
   start(saved);
   if(!db)return;
   await persist();
   serverMenu();
 }finally{saving=false;}
}
async function logoutPNR(){
 const prior=account;
 clearTimeout(backupTimer);
 account=null;old=null;panel=null;db=null;
 if(hosted())loginScreen();
 else{closeSheet();page='home';start(await bridge.postMessage({op:'load'}));}
 try{await serverCall('logout',{},prior);}catch{}
}
function syncLater(delay=1400){
 const who=account;
 if(!who||who.expired)return;
 clearTimeout(backupTimer);
 backupTimer=setTimeout(()=>{if(who===account)attempt(()=>backupPNR(who));},delay);
}
function backupStatus(who,msg){
 if(account!==who)return;
 who.note=msg;
 const node=$('pnrProgress');if(node)node.textContent=msg;
}
async function backupPNR(who=account){
 if(!who||who!==account)return;
 if(who.busy){who.repeat=true;return;}
 who.busy=true;
 let count=0;
 try{
   const jobs=[];
   for(const site of db.sites.filter(s=>!s.demo))for(const t of site.tables){
     const item=exported(site,t),id=t.id,body=JSON.stringify(item);
     if(body!==who.sent.get(id))jobs.push({id,body,item});
   }
   for(const job of jobs){
     if(who!==account)return;
     backupStatus(who,'Отправлено · '+count+' из '+jobs.length);
     await serverCall('backup',{source:(bridge?'ios_':'web_')+db.installation,data:job.item},who);
     who.sent.set(job.id,job.body);count++;
   }
   backupStatus(who,'Копии актуальны · '+new Date().toLocaleTimeString('ru-RU'));
 }catch(e){
   backupStatus(who,e.message||String(e));
   if(who===account&&!who.expired)syncLater(60000);
 }finally{
   who.busy=false;
   if(who.repeat&&who===account){who.repeat=false;syncLater();}
 }
}
function serverMenu(){
 if(!account){
   if(!bridge&&!hosted())return show('Сервер ПНР',()=>'<p>Запустите Start-Windows.cmd из комплекта сервера. Перенесите рабочие таблицы через экспорт ZIP и импорт после входа.</p>'+(current()?btn('share','Экспорт',exportsDialog,'btn soft'):''));
   return show('Сервер ПНР',()=>'<p>После входа откроется отдельное пространство сотрудника. Переносите таблицы из автономного режима через ZIP.</p>'+authFields());
 }
 const who=account;
 show('Сервер ПНР',()=>'<div class="btCard"><b>'+E(who.login)+' · '+(who.role==='admin'?'Администратор':'Сотрудник')+'</b><p id="pnrProgress" role="status">'+E(who.note)+'</p>'+
  (hosted()&&who.role==='admin'?btn('hub','Панель администратора',()=>window.open('/admin','_blank','noopener'),'btn primary'):'')+
  btn('refresh','Скопировать сейчас',()=>backupPNR(who),'btn soft')+'</div>'+
  box(row('table',who.role==='admin'?'Таблицы всех сотрудников':'Мои таблицы','Последние копии и сводка',()=>serverTables())+
      row('folder','История копий','Предыдущие версии и скачивание',()=>serverTables(true))+
      (who.role==='admin'?row('group','Сотрудники','Создать учётную запись или изменить доступ',()=>serverUsers()):''))+
  '<p>После сохранения изменений приложение отправляет копию при наличии связи. Если сети нет, повторяет попытку через минуту при открытом приложении и при следующем входе.</p>'+
  btn('back','К объектам',()=>go('home'),'btn primary')+btn('','Выйти из профиля',logoutPNR,'btn link'));
}
async function serverUsers(data){
 const {users}=data||await serverCall('users');
 show('Сотрудники',()=>btn('plus','Добавить сотрудника',()=>{
    show('Новый сотрудник',()=>inp('pnrNew','Логин','','autocapitalize="off"')+inp('pnrPass','Пароль от 12 символов','','type="password"')+
     btn('tick','Создать',async()=>serverUsers(await serverCall('create',{login:val('pnrNew'),password:$('pnrPass').value})),'btn primary'),undefined,()=>serverUsers(data));
   },'btn primary')+box(users.map(u=>u.role==='admin'?'<div class="boxrow"><b>'+E(u.login)+'</b> · Администратор</div>':
     row('group',u.login,u.enabled?'Доступ разрешён':'Доступ закрыт',()=>confirmAction(u.enabled?'Закрыть доступ?':'Открыть доступ?',u.login,
       async()=>serverUsers(await serverCall('access',{id:u.id,enabled:!u.enabled})),u.enabled?'Закрыть доступ':'Разрешить доступ',()=>serverUsers({users})))).join(''))+
   btn('back','Назад',serverMenu,'btn link'),undefined,serverMenu);
}
async function serverTables(history=false,offset=0){
 const {tables,more}=await serverCall('list',{history,offset});
 const sum=k=>tables.reduce((n,x)=>n+x.summary[k],0);
 const back=()=>serverTables(history,offset);
 const when=x=>new Date(x.saved*1000).toLocaleString('ru-RU');
 show(history?'История копий':'Таблицы на сервере',()=>
   (history?'':'<p>Сводка копий на этой странице</p>'+metrics([[sum('ready'),'С HEX'],[sum('pending'),'Без HEX'],[sum('empty'),'Свободно']]))+
   (tables.length?box(tables.map(x=>row('table',x.site+' · '+x.name,x.login+' · '+x.source.split('_')[0]+' · v'+x.revision+' · '+when(x)+' · HEX '+x.summary.ready+'/'+x.summary.total,()=>{
    const get=async()=>(await serverCall('read',{id:x.id})).data;
    show('Копия таблицы',()=>'<b>'+E(x.site+' · '+x.name)+'</b><p>'+E(x.login+' · '+x.source+' · v'+x.revision)+'<br>'+E(when(x))+'</p>'+
     metrics([[x.summary.ready,'С HEX'],[x.summary.pending,'Без HEX'],[x.summary.empty,'Свободно']])+
     '<p>Групп · '+x.summary.groups+' &nbsp; Повторов HEX · '+x.summary.duplicates+'</p>'+
     btn('share','Скачать JSON',async()=>send(x.name+'-v'+x.revision+'.json',enc.encode(JSON.stringify(await get(),null,2))),'btn primary')+
     btn('upload','Импортировать как копию',async()=>importRecords([await get()]),'btn soft')+
     '<p>Импорт создаёт отдельную таблицу в вашем профиле. Уже существующие таблицы сохранятся.</p>'+btn('back','К списку',back,'btn link'),undefined,back);
   })).join('')):empty('Копий пока нет','Создайте объект или импортируйте таблицу.'))+
   (offset?btn('back','Предыдущие 50',()=>serverTables(history,offset-50),'btn soft'):'')+
   (more?btn('forward','Ещё 50',()=>serverTables(history,offset+50),'btn soft'):'')+
   btn('back','К серверу',serverMenu,'btn link'),undefined,serverMenu);
}
