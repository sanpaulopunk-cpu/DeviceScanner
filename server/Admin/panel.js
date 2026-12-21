'use strict';
const by=id=>document.getElementById(id);
const esc=value=>String(value??'').replace(/[<>"'&]/g,x=>({'<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;','&':'&amp;'}[x]));
const icons={
 scanner:'M8 3H4v5m12-5h4v5M4 16v5h4m12-5v5h-4M2 12h20M8 7v2m4-2v2m4-2v2m-8 6v2m4-2v2m4-2v2',
 users:'M3 20v-2a5 5 0 0 1 5-5h3a5 5 0 0 1 5 5v2M6 7a3.5 3.5 0 1 0 7 0 3.5 3.5 0 1 0-7 0M16 4q6 3 0 6m2 4q4 1 3 6',
 mail:'M3 5h18v14H3ZM3 6l9 7 9-7',building:'M3 21h18M5 21V4h10v17m0-12h5v12M8 8h1m2 0h1m-4 4h1m2 0h1m-4 4h1m2 0h1',
 stats:'M4 20V10h3v10Zm7 0V4h3v16Zm7 0v-7h3v7Z',clock:'M4 8a9 9 0 1 1-1 6M3 3v6h6m3-2v5l3 2',
 config:'M4 6h7m4 0h5M4 12h3m4 0h9M4 18h10m4 0h2M11 4v4h4V4ZM7 10v4h4v-4Zm7 6v4h4v-4Z',
 backups:'M4 8h16v13H4ZM3 4h18v4H3Zm6 8h6',refresh:'M20 5v5h-5m5 0a8 8 0 1 0 0 5',
 plus:'M12 4v16M4 12h16',exit:'M10 4H4v16h6m-2-8h13m-4-4 4 4-4 4',close:'M5 5l14 14M19 5 5 19',
 tick:'M4 12l5 5L20 6',download:'M12 3v12m-5-5 5 5 5-5M4 17v4h16v-4',arrow:'M3 12h18m-6-6 6 6-6 6',
 grid:'M3 4h18v16H3ZM3 10h18M3 15h18M9 10v10',alert:'M12 3 2 21h20ZM12 10v4m0 3v.2'
};
const svg=n=>n?'<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="'+icons[n]+'"/></svg>':'';
const brand='<div class="brand">'+svg('scanner')+'<div>DeviceScanner<b>ПНР · Управление</b></div></div>';
const val=id=>by(id).value.trim();
const join=(arr,fn)=>arr.map(fn).join('');
const button=(caption,key,arg='',style='',icon='')=>'<button type="button" class="'+style+'" data-do="'+key+'" data-arg="'+esc(arg)+'">'+svg(icon)+esc(caption)+'</button>';
const primary=(caption,key,arg='',icon='')=>button(caption,key,arg,'primary',icon);
const btnlink=(caption,key,arg='')=>button(caption,key,arg,'link');
const fieldInput=(id,label,value='',add='')=>'<label>'+esc(label)+'<input id="'+id+'" value="'+esc(value)+'" '+add+'></label>';
const option=(v,label,sel)=>'<option value="'+esc(v)+'"'+(sel?' selected':'')+'>'+esc(label)+'</option>';
const selectField=(id,label,opts)=>'<label>'+label+'<select id="'+id+'">'+opts+'</select></label>';
const date=s=>new Date(s*1000).toLocaleString('ru-RU',{year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit'});
const pill=(s,cls='')=>'<span class="pill '+cls+'">'+esc(s)+'</span>';
const help=(s,cls='')=>'<div class="info '+cls+'">'+esc(s)+'</div>';
const nothing=(s,note='',action='')=>'<div class="empty"><span class="tile">'+svg('grid')+'</span><h3>'+esc(s)+'</h3><p>'+esc(note)+'</p>'+action+'</div>';
const list=(head,body,extra='')=>'<section class="list">'+(head?'<div class="spread head"><h2>'+esc(head)+'</h2>'+extra+'</div>':'')+body+'</section>';
const grid=(cols,rows)=>'<div class="scroll"><table><thead><tr>'+join(cols,c=>'<th>'+esc(c)+'</th>')+'</tr></thead><tbody>'+rows+'</tbody></table></div>';
const line=(...cells)=>'<tr>'+join(cells,c=>'<td>'+c+'</td>')+'</tr>';
const stat=(label,note,n,icon,color='')=>'<article class="stat"><div class="spread"><span class="label">'+esc(label)+'</span><span class="tile '+color+'">'+svg(icon)+'</span></div><strong>'+esc(n)+'</strong><small>'+esc(note)+'</small></article>';
const padded=body=>'<div class="card stack">'+body+'</div>';
const pages={
 stats:['Статистика','Монтаж и заполнение таблиц','stats'],
 objects:['Объекты','Дома, секции, этажи и приборы','building'],
 staff:['Сотрудники','Учётные записи и права доступа','users'],
 invites:['Приглашения','Регистрация по одноразовой ссылке','mail'],
 journal:['Журнал действий','История изменений на сервере','clock'],
 config:['Конфигуратор','Проект конфигурации ППК или КС по образцу','config'],
 backups:['Резервные копии','Версии таблиц и снимки базы','backups']
};
let auth=null,page='stats',data={tables:[],users:[]},selected,inviteData,historyRows=[],snapshots=[],logRows=[],moreLogs=false;
let config=null,timer,waiting=false,query='',filters={},journalQuery='',joinCode='',joinLogin='';
const workspace=by('workspace'),dlg=by('modal');
const endpoint=window.location.pathname;
const passwordInput=(id,label='Пароль от 12 символов')=>fieldInput(id,label,'','type="password" autocomplete="new-password" minlength="12" maxlength="256" required');
function modal(title,body,wide=false){
 dlg.className=wide?'broad':'';
 dlg.innerHTML='<div class="pad stack"><div class="spread"><h2 id="modalTitle">'+esc(title)+'</h2>'+button('Закрыть','close','','link','close')+'</div><div class="error" role="alert" id="modalError"></div>'+body+'</div>';
 if(!dlg.open)dlg.showModal();
 dlg.scrollTop=0;
}
function closeModal(){dlg.close();dlg.innerHTML='';}
function notice(msg){clearTimeout(timer);const box=by('notice');box.textContent=msg;box.hidden=false;timer=setTimeout(()=>box.hidden=true,5000);}
function warn(e){
 const area=by(dlg.open?'modalError':'error');
 if(area){area.textContent=e.message||String(e);area.scrollIntoView?.({block:'nearest'});}
 else notice(e.message||String(e));
}
function download(name,text){
 const link=document.createElement('a'),url=URL.createObjectURL(new Blob([text],{type:'application/json'}));
 link.href=url;link.download=name.replace(/[^\wа-яё.-]+/ig,'_');document.body.append(link);link.click();link.remove();setTimeout(()=>URL.revokeObjectURL(url),20000);
}
async function request(route,body={}){
 const controller=new AbortController(),timeout=setTimeout(()=>controller.abort(),route==='restore'||route==='snapshot'?120000:30000);
 let response,value;
 try{
   response=await fetch('/api/'+route,{method:'POST',credentials:'omit',cache:'no-store',redirect:'error',signal:controller.signal,
    headers:{'X-DeviceScanner':'1','Content-Type':'application/json',...(auth?{Authorization:'Bearer '+auth.token}:{})},body:JSON.stringify(body)});
   value=await response.json();
 }catch{throw Error('Нет ответа сервера. Проверьте соединение и обновите список перед повтором.');}
 finally{clearTimeout(timeout);}
 if(!response.ok){
   if(response.status===401&&auth)loginView();
   throw Error(value.error||'Ошибка сервера.');
 }
 return value;
}
function gate(body){
 workspace.innerHTML='<main class="gateScreen" id="gateMain"><div class="gate"><div class="welcome stack">'+brand+
   '<div class="error" id="error" role="alert"></div>'+body+'</div></div></main>';
}
function loginView(){
 auth=null;config=null;data={tables:[],users:[]};selected=inviteData=null;historyRows=[];logRows=[];snapshots=[];filters={};query=journalQuery='';
 closeModal();
 gate('<h1>Панель администратора</h1><p>Управление сотрудниками и данными объектов</p>'+
  fieldInput('login','Логин','admin','autocomplete="username"')+fieldInput('password','Пароль','','type="password" autocomplete="current-password"')+
  primary('Войти','login','','arrow')+'<a href="/">Открыть рабочие таблицы</a><small>ПНР · 0.5 · Для первого входа задайте пароль в окне запуска сервера.</small>');
 by('password').focus();
}
async function joinView(){
 joinCode=window.location.hash.slice(1);
 window.history.replaceState(null,'','/join');
 gate('<p>Проверяем приглашение…</p>');
 try{
   const info=await request('accept',{code:joinCode,preview:true});
   joinLogin=info.email;
   gate('<h1>Регистрация в ПНР</h1><p>'+esc(info.fullname||'Сотрудник')+' · '+esc(info.email)+'</p>'+
    passwordInput('newPassword')+passwordInput('again','Повторите пароль')+primary('Создать учётную запись','accept')+
    '<small>После регистрации входите с адресом почты и новым паролем. Ссылка действует один раз.</small>');
 }catch(e){gate('<h1>Приглашение недоступно</h1><p>'+esc(e.message)+'</p><p>Запросите у администратора новую ссылку или повторно откройте исходное письмо.</p><a href="/">Ко входу</a>');}
}
function shell(){
 workspace.innerHTML='<aside>'+brand+'<nav aria-label="Разделы">'+join(Object.entries(pages),([k,[name,,icon]])=>
  button(name,'go',k,'',icon).replace('type="button"',k===page?'type="button" aria-current="page"':'type="button"'))+'</nav>'+
  '<footer><small>'+esc(auth.login)+' · ПНР 0.5</small><a href="/" title="Рабочие таблицы">'+svg('grid')+'Рабочие таблицы</a>'+
  button('Выйти','logout','','','exit')+'</footer></aside><main><header class="spread"><div><h1>'+pages[page][0]+'</h1><p>'+pages[page][1]+'</p></div>'+
  button('Обновить','reload','','','refresh')+'</header><div class="stack"><div id="error" class="error" role="alert"></div><div id="body" class="stack"></div></div></main>';
}
async function navigate(key=page,reset=false){
 if(!Object.hasOwn(pages,key))return;
 if(reset){filters={};query='';journalQuery='';}
 const response=await request(key==='invites'?'invitations':key==='journal'?'journal':'overview',key==='journal'?{query:journalQuery}:{});
 if(key==='backups')snapshots=(await request('snapshots')).copies;
 closeModal();page=key;shell();
 if(key==='invites'){inviteData=response;invitationsView();}
 else if(key==='journal'){logRows=response.rows;moreLogs=response.more;journalView();}
 else{
   data=response;
   if(key==='staff')staffView();
   else if(key==='config')configView();
   else if(key==='backups')backupsView();
   else objectsView();
 }
 if(key!=='config')config=null;
 document.querySelector('nav [aria-current]')?.scrollIntoView?.({block:'nearest',inline:'nearest'});
 window.scrollTo(0,0);
}
function profileFields(u={}){
 return fieldInput('full','ФИО',u.fullname,'maxlength="100"')+
 fieldInput('email','Электронная почта',u.email,'type="email" placeholder="name@example.com" maxlength="60"')+
 '<div class="split">'+fieldInput('phone','Телефон',u.phone,'type="tel" maxlength="32"')+fieldInput('position','Должность',u.position,'maxlength="80"')+'</div>';
}
const profile=()=>({fullname:val('full'),email:val('email'),phone:val('phone'),position:val('position')});
function staffView(){
 by('body').innerHTML='<div class="spread"><h2>Учётные записи · '+data.users.length+'</h2><div class="flex">'+button('Создать вручную','person','','','plus')+primary('Пригласить','compose','','mail')+'</div></div>'+
  list('',grid(['Сотрудник','Контакты','Статус','Таблиц','Действия'],join(data.users,u=>line(
   '<b>'+esc(u.fullname||u.login)+'</b><small>'+esc(u.role==='admin'?'Администратор':u.position||'Сотрудник')+'</small><small>Логин · '+esc(u.login)+'</small>',
   esc(u.email||'—')+'<small>'+esc(u.phone)+'</small>',pill(u.enabled?'Активен':'Заблокирован',u.enabled?'green':''),
   data.tables.filter(t=>t.owner===u.id).length,
   '<div class="flex">'+btnlink('Изменить','person',u.id)+(u.role==='admin'?'':button(u.enabled?'Закрыть доступ':'Вернуть доступ','access',u.id,u.enabled?'danger link':'link'))+'</div>'))))+
  '<p>Сотрудник видит свои серверные таблицы. Администратор видит все. Блокировка завершает активные сеансы сотрудника.</p>';
}
function person(id){
 const u=data.users.find(x=>x.id===id);
 modal(u?'Изменить профиль':'Создать сотрудника',
  (u?help('Логин для входа останется прежним · '+u.login):fieldInput('personLogin','Логин или почта','','maxlength="60"'))+
  profileFields(u)+(u?'':passwordInput('personPass'))+primary('Сохранить','savePerson',id||''));
}
function invitationsView(){
 const state={pending:['Ждёт регистрации','amber'],revoked:['Отозвано',''],expired:['Срок истёк',''],failed:['Ошибка SMTP','amber'],accepted:['Зарегистрирован','green']};
 const inv=inviteData.invitations;
 by('body').innerHTML='<div class="spread"><div><h2>Приглашения · '+inv.length+'</h2><small>'+esc(inviteData.origin)+'</small></div>'+primary('Пригласить сотрудника','compose','','mail')+'</div>'+
  help(inviteData.smtp?'Почтовый сервер настроен. Доступны отправка письма и создание ссылки.':
   inviteData.origin.startsWith('http:')?'Локальная проверка. Откройте ссылку на этом компьютере в отдельном профиле браузера. Почтовая отправка требует HTTPS и настроенного SMTP.':
   'Можно создать ссылку. Для отправки писем настройте SMTP.',inviteData.smtp?'green':'')+
  list('',inv.length?grid(['Получатель','Создано','Срок до','Способ','Статус',''],join(inv,i=>line(
    '<b>'+esc(i.fullname||i.email)+'</b><small>'+esc(i.fullname?i.email:'')+'</small>',date(i.issued),date(i.expires),i.channel==='link'?'Ссылка':'Почта',
    pill(...state[i.state]),i.state==='pending'?button('Отозвать','revoke',i.id,'link danger'):''))):nothing('Приглашений пока нет','Укажите почту сотрудника, чтобы создать одноразовую ссылку.'));
}
async function compose(){
 inviteData=await request('invitations');
 modal('Пригласить сотрудника',profileFields()+
  help('Почта станет логином. Ссылка действует 48 часов и заменяет предыдущее приглашение на этот адрес.')+
  (inviteData.smtp?primary('Отправить письмо','issue','smtp','mail'):help('Письмо отправлено не будет. Сохраните ссылку сразу после создания.'))+
  button('Создать ссылку','issue','link',inviteData.smtp?'':'primary'));
}
function journalView(){
 by('body').innerHTML='<div class="flex">'+fieldInput('logQuery','Поиск по сотруднику, объекту или изменению',journalQuery,'maxlength="100"')+
   button('Найти','searchLog')+btnlink('Сбросить','clearLog')+'</div>'+
   list('',logRows.length?grid(['Дата и время','Кто','Действие','Объект','Подробности'],join(logRows,r=>line(
    '<span class="nowrap">'+date(r.at)+'</span>',esc(r.actor),'<b>'+esc(r.action)+'</b>',esc(r.target||'—'),esc(r.detail||'—')))):nothing('Нет событий','Журнал собирает события с момента обновления сервера.'))+
   (moreLogs?button('Показать ещё','moreLog'):'');
}

const tableTitle=t=>[t.kind,t.name].filter(Boolean).join(' ');
const where=t=>[t.site,t.section?'Секция '+t.section:'',t.floor?'Этаж '+t.floor:'',tableTitle(t)].filter(Boolean).join(' / ');
const employee=t=>t.fullname||t.login;
const platform=t=>({android:'Android',web:'Браузер',ios:'iOS'}[t.source.split('_')[0]]||t.source);
const sortRu=(a,b)=>a.localeCompare(b,'ru',{numeric:true});
const sum=(items,key)=>items.reduce((n,r)=>n+(r[key]||0),0);
function filtered(){
 return data.tables.filter(t=>(!query||[where(t),t.login,t.fullname,t.source].join(' ').toLowerCase().includes(query.toLowerCase()))&&
  Object.entries(filters).every(([k,v])=>!v||(k==='status'?(v==='pending'?t.pending>0:v==='dupes'?t.duplicates>0:t.empty>0):String(t[k]||'—')===v)));
}
function filterMenu(){
 const props={site:'Объект',section:'Секция',floor:'Этаж',kind:'Прибор',login:'Сотрудник'};
 const sub=Object.entries(props).map(([k,name])=>{
    const values=[...new Set(data.tables.filter(t=>!['section','floor'].includes(k)||!filters.site||t.site===filters.site).map(t=>t[k]||'—'))].sort(sortRu);
    return selectField('find_'+k,name,option('','Все')+join(values,x=>option(x,x,x===filters[k])));
 }).join('');
 return '<div class="filters">'+fieldInput('query','Поиск',query,'placeholder="Дом, ППК, сотрудник"')+sub+
  selectField('find_status','Проверка',option('','Все')+option('pending','Без HEX',filters.status==='pending')+
   option('dupes','Дубли HEX',filters.status==='dupes')+option('empty','Пустые слоты',filters.status==='empty'))+btnlink('Сбросить','clear')+'</div>';
}
const tip='Создайте объект в рабочем приложении и сохраните таблицу. В разделе «Сервер ПНР» нажмите «Скопировать сейчас».';
function objectsView(){
 by('body').innerHTML=padded(filterMenu())+'<div class="stack" id="results"></div>';
 drawTables();
}
function drawTables(){
 const tables=filtered(),ready=sum(tables,'ready'),missing=sum(tables,'pending'),total=sum(tables,'total'),mounted=sum(tables,'installed');
 const count=new Set(tables.map(t=>t.site)).size;
 const cards='<div class="stats">'+stat('Объекты',tables.length+' таблиц',count,'building')+stat('Монтаж','Отмечено вручную',mounted,'tick','green')+
  stat('Заполнено','Из '+total+' слотов',ready+missing,'grid')+stat('Без HEX','С привязкой или типом',missing,'alert',missing?'amber':'green')+'</div>';
 if(!tables.length){
   by('results').innerHTML=cards+list('',nothing(data.tables.length?'Ничего не найдено':'Серверные таблицы пока не поступали',data.tables.length?'Выберите другие условия.':tip,
     data.tables.length?btnlink('Сбросить фильтры','clear'):'<a href="/">Открыть рабочие таблицы</a>'));return;
 }
 const sourceNames=[...new Set(tables.map(t=>t.site))].sort(sortRu);
 function bars(key,label){
   return padded('<h2>'+label+'</h2>'+join(sourceNames.map(x=>{
     const entries=tables.filter(r=>r.site===x);
     const n=sum(entries,key),max=sum(entries,'total');
     return '<div class="progress"><b>'+esc(x)+'</b><progress value="'+n+'" max="'+Math.max(max,1)+'"></progress><span>'+n+' / '+max+'</span></div>';
   }),x=>x));
 }
 const note='<small>Статистика учитывает последние копии по сотруднику, источнику, объекту и таблице. Один прибор из разных источников может учитываться несколько раз. Монтаж подтверждается в карточке прибора.</small>';
 const dupes=sum(tables,'duplicates');
 const order=(a,b)=>sortRu(where(a),where(b));
 const rows=page==='stats'?tables:tables.slice().sort(order);
 by('results').innerHTML=cards+(page==='stats'?'<div class="split">'+bars('ready','С HEX по объектам')+bars('installed','Монтаж по объектам')+'</div>':'')+note+
  (dupes?help('Повторяющихся HEX внутри таблиц · '+dupes+'. Используйте фильтр «Дубли HEX».','amber'):'')+
  list(page==='stats'?'Последние обновления':'Приборы · '+tables.length,grid(['Объект и прибор','Сотрудник','Монтаж','С HEX','Без HEX','Обновлено',''],join(rows.slice(0,page==='stats'?8:rows.length),t=>line(
   '<div class="wide"><b>'+esc(t.site)+'</b><small>'+esc([t.section?'Секция '+t.section:'',t.floor?'Этаж '+t.floor:'',tableTitle(t)].filter(Boolean).join(' · '))+'</small></div>',
   esc(employee(t))+'<small>'+esc(platform(t))+' · v'+t.revision+'</small>',t.installed+' / '+t.total,t.ready,pill(t.pending,t.pending?'amber':'green')+(t.duplicates?'<small>Дублей · '+t.duplicates+'</small>':''),
   date(t.saved),btnlink('Открыть','detail',t.id)))),page==='stats'?btnlink('Все приборы','allObjects'):'');
}
function tableMeta(id){
 const t=data.tables.find(t=>t.id===id);
 requireThat(t,'Обновите список таблиц.');
 return t;
}
function downloadTable(value){
 download(value.data.table.name+'-v'+value.revision+'.json',JSON.stringify(value.data,null,2));
}
async function details(id){
 selected=await request('detail',{id});
 const t=tableMeta(id);
 requireThat(selected.id===selected.latest,'Есть более новая копия. Обновите список.');
 const parsed=parseTable(selected.data).t;
 modal(tableTitle(t),'<div><b>'+esc(where(t))+'</b><p>'+esc(employee(t))+' · '+esc(t.source)+' · v'+t.revision+'</p></div>'+
  '<div class="flex">'+button('Скачать JSON','export','','','download')+button('Версии','versions',id,'','clock')+
  button('В конфигуратор','chooseConfig',id,'','config')+'</div>'+
  (!t.nativeKind?'<div class="flex">'+selectField('setKind','Вид прибора для копий этого источника',option('','Без пометки')+option('ППК','ППК',t.kind==='ППК')+option('КС','КС',t.kind==='КС'))+button('Сохранить вид','kind',id)+'</div>':'')+
  help('Подтвердите установку только проверенных устройств. Отметки хранятся на сервере и снимаются при замене привязки.')+
  grid(['Установлен','Слот','Тип','Группа','Серийный номер','HEX'],join(parsed.rows,r=>line(
   (r.sn||r.hex)?'<input type="checkbox" data-mounted="'+r.n+'" aria-label="Монтаж слота '+r.n+'" '+(selected.mounted.includes(r.n)?'checked':'')+'>':'—',
   r.n,esc(r.type||'—'),esc(groupName(parsed,r.g)),esc(r.sn||'—'),r.hex?'<b>'+esc(r.hex)+'</b>':bound(r)?pill('Нет HEX','amber'):'—')))+
  '<div class="spread"><span id="mountCount" class="muted">Установлено · '+selected.mounted.length+'</span>'+primary('Сохранить отметки','mount',id,'tick')+'</div>',true);
}
const marked=()=>[...dlg.querySelectorAll('[data-mounted]:checked')].map(e=>Number(e.dataset.mounted));
async function versions(id){
 const t=tableMeta(id);
 historyRows=(await request('versions',{id})).versions;
 requireThat(historyRows[0]?.id===id,'Обновите список. Поступила новая версия.');
 modal('История таблицы','<b>'+esc(where(t))+'</b><p>'+esc(t.login)+' · '+esc(t.source)+'</p>'+
  help('Возврат создаёт новую версию на сервере. Чтобы продолжить с неё на телефоне, импортируйте копию. Сохранение на старом устройстве может снова обновить таблицу.')+
  grid(['Версия','Сохранена','С HEX','Без HEX','Действие'],join(historyRows,v=>line('v'+v.revision,date(v.saved),
   v.summary.ready,v.summary.pending,'<div class="flex">'+btnlink('Скачать','downloadVersion',v.id)+
   (v.id!==id?btnlink('Восстановить','askRevert',v.id):pill('Текущая','green'))+'</div>'))),true);
}
function backupsView(){
 by('body').innerHTML=help('Снимки сохраняются на компьютере сервера в папке %LOCALAPPDATA%\\DeviceScanner-PNR\\Backups. Храните отдельную копию этой папки вне компьютера.')+
 list('Снимки базы',snapshots.length?grid(['Дата','Размер','Файл',''],join(snapshots,s=>line(date(s.at),Math.ceil(s.size/1024)+' КБ',esc(s.name),btnlink('Восстановить таблицы','askRestore',s.name)))):nothing('Нет снимков','Создайте снимок перед массовым изменением данных.'),
 primary('Создать снимок','snapshot','','backups'))+
 list('История по приборам',data.tables.length?grid(['Объект','Владелец','Источник','Версия',''],join(data.tables,t=>line(
  esc(where(t)),esc(t.login),esc(platform(t))+'<small>'+esc(t.source)+'</small>','v'+t.revision,btnlink('Все версии','versions',t.id)))):nothing('Пока нет таблиц',tip));
}
function restoreDialog(name){
 requireThat(snapshots.some(s=>s.name===name),'Обновите список снимков.');
 modal('Восстановить таблицы?',help(name)+
  '<p>Изменившиеся таблицы и отметки монтажа из снимка станут новыми версиями. Сервер сохранит страховочный снимок. Текущие сотрудники, пароли, журнал и новые таблицы сохранятся. Данные в приложениях останутся прежними.</p>'+
  help('Остановите отправку с телефонов до сверки. Если это снимок версии 0.4, используйте восстановление при остановленном сервере из инструкции.','amber')+
  fieldInput('restorePassword','Пароль администратора','','type="password" autocomplete="current-password"')+
  primary('Подтвердить восстановление','restore',name));
}


function configView(id=0){
 config=null;
 if(!data.tables.length){by('body').innerHTML=list('',nothing('Выберите исходные данные',tip));return;}
 const t=data.tables.find(t=>t.id===id);
 by('body').innerHTML=help('Шаблон обрабатывается в этом браузере. На сервер поступают только номер версии, тип прибора и номера выбранных слотов. Готовый JSON может содержать пароли и ключи исходной выгрузки.')+
 padded('<h2>1. Таблица и образец</h2>'+selectField('draftTable','Последняя серверная копия',option('','Выберите таблицу')+
  join(data.tables,r=>option(r.id,where(r)+' · '+r.login+' · '+platform(r)+' · #'+r.id,r.id===id)))+
  selectField('draftKind','Прибор',option('','Укажите вид прибора')+option('ППК','ППК',t?.kind==='ППК')+option('КС','КС',t?.kind==='КС'))+
  '<div class="split">'+fieldInput('template','Целевая выгрузка JSON','','type="file" accept=".json,application/json"')+
  fieldInput('donor','Образцы УСО из другого JSON (по желанию)','','type="file" accept=".json,application/json"')+'</div>'+
  '<p>По умолчанию образцы берутся из целевой выгрузки. Используйте конфигурацию именно того прибора, для которого готовится проект.</p>'+
  '<div>'+primary('Разобрать шаблон','parseConfig','','arrow')+'</div>')+'<div class="stack" id="matches"></div>';
}
async function fromFile(file){
 requireThat(file&&file.size>0&&file.size<8000000,'Укажите шаблон JSON размером до 8 МБ.');
 try{return parseTemplate(await file.text());}catch(e){if(e instanceof SyntaxError)throw Error('Не удалось прочитать JSON. Проверьте кодировку и файл.');throw e;}
}
async function parseConfig(){
 config=null;by('matches').innerHTML='';
 const id=Number(val('draftTable')),meta=tableMeta(id),kind=val('draftKind');
 requireThat(kind&&(!meta.kind||kind===meta.kind),'Сверьте вид прибора с выбранной таблицей.');
 const template=by('template').files[0],donor=by('donor').files[0];
 const base=await fromFile(template),profiles=donor?await fromFile(donor):base;
 const current=await request('detail',{id});
 requireThat(current.latest===id,'Обновите список. Поступила новая версия таблицы.');
 const t=parseTable(current.data).t;
 const {eligible,skipped}=draftRows(t,base,profiles);
 requireThat(id===Number(val('draftTable'))&&kind===val('draftKind')&&template===by('template').files[0]&&donor===by('donor').files[0],'Изменились параметры. Повторите проверку.');
 config={id,kind,t,base,profiles};
 const rows=join(eligible,d=>{
    const candidates=join(d.candidates,i=>{
      const v=profiles.dev[i];
      return option(i,'№ '+(i+1)+' · '+(v.name||'без имени')+' · тип '+v.dev_type+' · маска '+v.reaction_mask+(profiles.att[i]?' · вложение':'')+(v.disabled?' · отключён':''));
    });
    const target=d.n-1;
    return line('<b>№ '+d.n+'</b><small>'+esc(d.name)+'</small>',esc(d.hex)+'<small>Код приложения '+d.type+'</small>',
      esc(d.old.serial?usoHex(d.old.serial):'Свободно')+'<small>Тип '+d.old.dev_type+(base.att[target]?' · вложение':'')+'</small>',
      esc(d.group?d.group+' · '+groupName(t,d.group):'Без группы')+'<small>В приборе · '+esc(d.group?base.groups[d.group-1]?.name||'без имени':'—')+'</small>',
      '<select aria-label="Образец слота '+d.n+'" data-profile="'+d.n+'" data-exact="'+(profiles===base&&d.candidates.includes(target)?target:'')+'">'+option('','Пропустить')+candidates+'</select>');
 });
 by('matches').innerHTML=padded('<h2>2. Сопоставление УСО</h2><p>'+esc(base.label)+' · '+esc(base.version)+'</p><p>Источник профилей · '+esc(profiles.label)+'</p>'+
   help('Кандидаты подобраны по коду приложения или коду с установленным старшим битом. Это подсказка. Сверьте тип, реакции, группы и вложения по проекту. Позиции без выбранного образца останутся без изменений.','amber')+
   (skipped.length?'<details><summary>Пропущено · '+skipped.length+'</summary>'+join(skipped,x=>'<small>№ '+x.n+' · '+esc(x.reason)+'</small>')+'</details>':'')+
   (eligible.length?'<div class="flex">'+(profiles===base?button('Подставить совпадающие позиции','exact'):'')+button('Очистить выбор','emptyProfiles')+'</div>'+
    grid(['Слот','Новый HEX','Сейчас','Группа','Взять настройки из слота'],rows)+
    primary('Проверить изменения','preview','','arrow'):nothing('Совместимых позиций нет','Проверьте HEX, типы и выберите подходящий файл с образцами.')));
 by('matches').scrollIntoView?.({behavior:'smooth'});
}
function preview(){
 requireThat(config,'Выберите шаблон заново.');
 const choices=[...document.querySelectorAll('[data-profile]')].filter(s=>s.value!=='').map(s=>({n:+s.dataset.profile,from:+s.value}));
 const {base,t,profiles,kind}=config;
 const result=compileDraft(t,base,profiles,choices);
 config.draft=result;
 modal('3. Проверка проекта · '+kind,
   '<b>'+esc(where(tableMeta(config.id)))+'</b><p>Изменятся '+result.diff.length+' слотов. Сохранятся ещё '+result.retained+' привязок из целевого файла.</p>'+
   help('Каждая выбранная позиция получает весь профиль образца, включая реакции, события, состояние отключения и вложения. HEX, группа и имя берутся из таблицы. Группы и автоматика прибора остаются прежними.','amber')+
   grid(['Слот','Образец','HEX','Тип','Группа','Маска','Вложение'],join(result.diff,d=>line(
     '№ '+d.n+'<small>'+esc(d.name)+'</small>','№ '+d.from+(d.disabled?'<small>Отключён</small>':''),esc(d.before+' → '+d.hex),
     d.oldType+' → '+d.type,d.oldGroup+' → '+d.group,d.oldMask+' → '+d.mask,
     (d.oldAttachment?'Да':'Нет')+' → '+(d.attachment?'Да':'Нет'))))+
   '<label class="check"><input type="checkbox" id="draftConsent">Сверил образцы, оставшиеся привязки и номера групп. Сохранить проект для проверки в штатной программе.</label>'+
   primary('Скачать проект JSON','saveDraft','','download'),true);
}
async function act(key,arg){
 const id=Number(arg);
 switch(key){
  case 'login':{
   const result=await request('login',{login:val('login'),password:by('password').value});
   by('password').value='';
   auth=result;
   if(result.role!=='admin'){
     try{await request('logout');}finally{auth=null;}
     throw Error('Требуются права администратора. Для работы со своими таблицами перейдите по ссылке ниже.');
   }
   await navigate('stats',true);break;
  }
  case 'logout':
   try{await request('logout');}finally{loginView();}break;
  case 'accept':{
   const password=by('newPassword').value;
   requireThat(password===by('again').value,'Пароли не совпадают.');
   requireThat([...password].length>=12,'Пароль должен содержать минимум 12 символов.');
   await request('accept',{code:joinCode,password});joinCode='';
   gate('<h1>Профиль создан</h1>'+help('Ваш логин · '+joinLogin,'green')+'<p>Войдите с новым паролем и откройте свои объекты.</p><a class="button primary" href="/">Войти в DeviceScanner</a>');break;
  }
  case 'go':return navigate(arg,true);
  case 'reload':return navigate();
  case 'close':return closeModal();
  case 'person':return person(id);
  case 'savePerson':{
    const values=profile();
    if(id)await request('edituser',{...values,id});
    else await request('create',{...values,login:val('personLogin'),password:by('personPass').value});
    await navigate();notice('Профиль сохранён');break;
  }
  case 'access':{
    const u=data.users.find(r=>r.id===id);
    modal(u.enabled?'Закрыть доступ?':'Вернуть доступ?',help(u.login)+
      '<p>'+(u.enabled?'Сеансы сотрудника завершатся. Его таблицы останутся на сервере.':'Сотрудник снова сможет войти в приложение.')+'</p>'+
      primary('Подтвердить','toggleAccess',id));break;
  }
  case 'toggleAccess':
    await request('access',{id,enabled:!data.users.find(r=>r.id===id).enabled});await navigate();break;
  case 'compose':return compose();
  case 'issue':{
    const result=await request('invite',{...profile(),channel:arg});
    // Show the one-time link even if a subsequent refresh is interrupted.
    if(result.link){
      modal('Ссылка на регистрацию',help('Скопируйте ссылку сейчас. Повторно показать её будет нельзя.')+
       '<label>Приглашение для '+esc(result.email)+'<textarea rows="4" readonly id="inviteUrl">'+esc(result.link)+'</textarea></label>'+
       (inviteData.origin.startsWith('http:')?help('Эта ссылка доступна только на этом компьютере. Откройте её в отдельном профиле браузера.','amber'):'')+
       '<div class="flex">'+primary('Копировать','copy')+button('К приглашениям','go','invites')+'</div>');
      if(page==='invites'){inviteData=await request('invitations');invitationsView();}
    }else{await navigate('invites');notice('Почтовый сервер принял письмо');}
    break;
  }
  case 'copy':{
    by('inviteUrl').select();
    try{await navigator.clipboard.writeText(by('inviteUrl').value);by('modalTitle').textContent='Ссылка скопирована';}
    catch{throw Error('Ссылка выделена. Нажмите Ctrl+C для копирования.');}break;
  }
  case 'revoke':await request('revoke',{id});await navigate();break;
  case 'searchLog':journalQuery=val('logQuery');return navigate();
  case 'clearLog':journalQuery='';return navigate();
  case 'moreLog':{
   const j=await request('journal',{query:journalQuery,before:logRows[logRows.length-1].id});
   logRows.push(...j.rows);moreLogs=j.more;journalView();break;
  }
  case 'clear':filters={};query='';objectsView();break;
  case 'allObjects':return navigate('objects');
  case 'detail':return details(id);
  case 'kind':await request('kind',{id,kind:val('setKind')});await navigate();notice('Вид прибора сохранён');break;
  case 'mount':await request('mount',{id,slots:marked(),before:selected.mounted});await navigate();notice('Отметки монтажа сохранены');break;
  case 'export':downloadTable(selected);break;
  case 'versions':return versions(id);
  case 'downloadVersion':return downloadTable(await request('detail',{id}));
  case 'askRevert':modal('Вернуть версию v'+historyRows.find(r=>r.id===id).revision+'?',
   '<p>Будет добавлена новая копия с указанными данными. Предыдущие версии сохранятся.</p>'+primary('Восстановить','revert',id));break;
  case 'revert':{
    const r=await request('revert',{id,current:historyRows[0].id});await navigate();notice(r.changed?'Восстановлено как v'+r.revision:'Данные уже совпадают');break;
  }
  case 'snapshot':await request('snapshot');await navigate();notice('Снимок проверен и сохранён');break;
  case 'askRestore':return restoreDialog(arg);
  case 'restore':{
    const out=await request('restore',{name:arg,password:by('restorePassword').value});
    await navigate();notice('Восстановлено таблиц · '+out.changed+' из '+out.total);break;
  }
  case 'chooseConfig':await navigate('config',true);configView(id);break;
  case 'parseConfig':return parseConfig();
  case 'exact':case 'emptyProfiles':
   for(const e of document.querySelectorAll('[data-profile]'))e.value=key==='exact'?e.dataset.exact:'';
   break;
  case 'preview':return preview();
  case 'saveDraft':{
   requireThat(by('draftConsent').checked,'Подтвердите проверку выбранных профилей.');
   const {id,kind,draft,t}=config;
   await request('draft',{id,kind,slots:draft.diff.map(d=>d.n)});
   download('Проект-'+kind+'-'+t.name+'-v'+tableMeta(id).revision+'.json',draft.output);closeModal();
   notice('Проект подготовлен. Проверьте его на стенде.');break;
  }
 }
}
async function command(key,arg=''){
 if(waiting)return;
 const error=by(dlg.open?'modalError':'error');
 if(error)error.textContent='';
 waiting=true;
 document.body.setAttribute('aria-busy','true');
 try{await act(key,arg);}
 catch(e){warn(e);}
 finally{waiting=false;document.body.removeAttribute('aria-busy');}
}
document.addEventListener('click',e=>{
 const target=e.target.closest('button[data-do]');
 if(target)command(target.dataset.do,target.dataset.arg);
});
document.addEventListener('input',e=>{
 if(e.target.id==='query'){query=e.target.value.trim();drawTables();}
});
document.addEventListener('change',e=>{
 const id=e.target.id;
 if(id?.startsWith('find_')){
   const key=id.slice(5);
   filters[key]=e.target.value;
   if(key==='site'){filters.section=filters.floor='';objectsView();}else drawTables();
 }
 if(e.target.dataset?.mounted)by('mountCount').textContent='Установлено · '+marked().length;
 if(['draftTable','draftKind','template','donor'].includes(id)){
   config=null;by('matches').innerHTML='';
   if(id==='draftTable')by('draftKind').value=data.tables.find(r=>r.id===+e.target.value)?.kind||'';
 }
});
document.addEventListener('keydown',e=>{
 if(e.key==='Enter'&&['password','again','logQuery'].includes(e.target.id)){
   e.preventDefault();command(({password:'login',again:'accept',logQuery:'searchLog'})[e.target.id]);
 }
});
dlg.addEventListener('cancel',e=>{if(waiting)e.preventDefault();});
window.addEventListener('pageshow',event=>{if(event.persisted)window.location.reload();});
if(endpoint==='/join')joinView();else loginView();

