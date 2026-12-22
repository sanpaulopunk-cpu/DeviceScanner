// The local file and the authenticated HTTP client use separate browser stores.
// Only explicit ZIP imports cross this boundary. Never send the demo workspace.
function workSites() {
  return db.sites.filter(s => !s.demo && s.tables.length);
}
function downloadSites() {
  const files = [];
  for (const s of workSites()) for (const t of s.tables) {
    files.push(['table-' + (files.length + 1) + '.json', JSON.stringify(exported(s,t))]);
  }
  requireThat(files.length, 'Нет рабочих таблиц для переноса.');
  requireThat(files.length <= 300, 'Больше 300 таблиц. Сохраните каждый объект отдельно через Экспорт → Весь объект · ZIP.');
  send('PRIME-objects.zip', zipFiles(files));
}
function offlineNotice() {
  const sites = workSites(), count = sites.reduce((n,s) => n+s.tables.length,0);
  return '<section class="pnrTransfer"><b>Только на этом компьютере</b>'+
    '<p>Вход на сервер открывает отдельный профиль. Локальные ЖК в него не попадут автоматически.</p>'+
    (count ? '<p>Рабочих ЖК · '+sites.length+' &nbsp; Таблиц · '+count+'</p>'+
      btn('share','Скачать все ЖК одним ZIP',downloadSites,'btn soft')+
      '<p>Войдите на сервер и выберите «Перенести ЖК из ZIP». Демо в архив не входит.</p>' : '')+
    '</section>';
}
function chooseTransfer() {
  requireThat(account && !account.expired, 'Войдите под нужным сотрудником.');
  const input = $('pnrZipFiles');
  input.value = '';
  input.click();
}
const normalizedName = name => name.trim().normalize('NFC').toLowerCase();
const tableKey = (s,t) => JSON.stringify([normalizedName(s),normalizedName(t)]);

async function planTransfer(files, who) {
  requireThat(who && who===account && !who.expired, 'Войдите на сервер.');
  requireThat(files.length && files.reduce((n,f)=>n+f.size,0)<=24000000,
              'Выбирайте архивы партиями до 24 МБ.');
  const incoming=[];
  for(const file of files) {
    try {
      requireThat(/\.zip$/i.test(file.name),'Выберите ZIP с таблицами.');
      const records = await readZip(new Uint8Array(await file.arrayBuffer()));
      for(const entry of records) {
        const items=Array.isArray(entry?.tables) ? entry.tables.map(table=>({jk:entry.jk,table})) : [entry];
        for(const item of items) {
          requireThat(incoming.length<300,'Разделите перенос на партии до 300 таблиц.');
          incoming.push(parseTable(item));
        }
      }
    } catch (e) { throw Error(file.name+' — '+e.message); }
  }
  requireThat(incoming.length,'В архивах нет таблиц.');
  requireThat(who===account,'Профиль сменился. Выберите архивы заново.');
  const known = new Set();
  for(const s of workSites()) for(const t of s.tables) known.add(tableKey(s.name,t.name));
  for(let offset=0;;) {
    const {tables, more}=await serverCall('list',{offset},who);
    for(const t of tables) if(t.login===who.login) known.add(tableKey(t.site,t.name));
    if(!more)break;
    requireThat(tables.length,'Сервер вернул пустую страницу списка.');
    offset+=tables.length;
  }
  const groups=new Map();
  for(const r of incoming) {
    const name=normalizedName(r.site);
    if(!groups.has(name))groups.set(name,{name:r.site,add:[],skip:[]});
    const group=groups.get(name),id=tableKey(r.site,r.t.name);
    if(known.has(id))group.skip.push(r.t.name);
    else { group.add.push(r.t); known.add(id); }
  }
  return [...groups.values()];
}

async function applyTransfer(groups,who) {
  requireThat(who && who===account && !who.expired,'Войдите в исходный профиль.');
  const additions=groups.filter(g=>g.add.length);
  requireThat(additions.length,'Все названия уже встречались.');
  const first=additions[0].add[0];
  await change(()=>{
    for(const group of additions) {
      let target=db.sites.find(s=>!s.demo && normalizedName(s.name)===normalizedName(group.name));
      if(!target) {target=site(group.name);db.sites.push(target);}
      requireThat(target.tables.length+group.add.length<=250,group.name+' — больше 250 таблиц.');
      for(const item of group.add) {
        requireThat(!target.tables.some(t=>normalizedName(t.name)===normalizedName(item.name)),
                    'Список изменился. Выберите архивы ещё раз.');
        target.tables.push(item);
      }
      if(group===additions[0])pick(target,first);
    }
  },'home','',false);
  if(who!==account || !db.sites.some(s=>s.tables.includes(first)))return;
  old=null;
  serverMenu();
  await backupPNR(who);
}

async function previewTransfer(files) {
  const who=account;
  show('Проверка архивов',()=>'<p>Сверяем имена ЖК и таблиц с профилем на сервере…</p>');
  const dialog=$('st');
  const groups=await planTransfer(files,who);
  if(who!==account || !sheet.open || $('st')!==dialog)return;
  const count=groups.reduce((n,g)=>n+g.add.length,0);
  const skipped=groups.reduce((n,g)=>n+g.skip.length,0);
  show('Перенос ЖК',()=>'<p>Владелец · <b>'+E(who.login)+'</b></p>'+
    (who.role==='admin'?'<div class="hint">Таблицы будут принадлежать администратору. Для передачи сотруднику войдите под его логином.</div>':'')+
    groups.map(g=>'<div class="btCard"><b>'+E(g.name)+'</b><p>К добавлению · '+g.add.length+'</p>'+
      (g.skip.length?'<p>Пропущены · '+E(g.skip.join(', '))+'</p>':'')+'</div>').join('')+
    (skipped?'<p>Пропущено по совпадению имён ЖК и таблицы · '+skipped+'. Содержимое может отличаться. Существующие данные не заменяются. Для отдельной копии используйте обычный импорт.</p>':'')+
    (count?btn('upload','Перенести на сервер · '+count,()=>applyTransfer(groups,who),'btn primary'):
      '<p>Новых таблиц нет. Проверьте копии на сервере.</p>')+
    btn('back','К серверу',serverMenu,'btn soft'));
}
$('pnrZipFiles').onchange=()=>{
  const files=Array.from($('pnrZipFiles').files);
  if(files.length)attempt(()=>previewTransfer(files));
};
