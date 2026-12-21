'use strict';
// Preserve leading zeroes. Do not fetch a URL supplied by a barcode.
function rubetekHex(html,sn=''){
 const text=String(html).replace(/<!--[\s\S]*?-->/g,' ')
   .replace(/<(script|style|noscript)\b[^>]*>[\s\S]*?<\/\1\s*>/gi,' ')
   .replace(/<[^>]+>/g,' ').replace(/&(?:nbsp|#160|#x0*a0);/gi,' ')
   .replace(/&(?:colon|#58|#x0*3a);/gi,':').replace(/\s+/g,' ');
 const serial=text.match(/(?:Serial number|Серийный номер)\s*[:：]?\s*([0-9]{16})(?!\d)/i);
 requireThat(!sn||!serial||sn===serial[1],'Rubetek вернул карточку другого серийного номера. HEX не сохранён.');
 const matches=[...text.matchAll(/\bHEX\s*[:：]\s*(?:0x)?([a-f0-9]{1,8})\b/gi)].map(m=>hexValue(m[1]));
 requireThat(matches.length>0,'Страница открылась, но поле HEX не найдено. Проверьте номер и карточку Rubetek.');
 requireThat(new Set(matches.map(hkey)).size===1,'На странице несколько разных HEX. Проверьте номер вручную.');
 const pair=text.match(/(?:Device ID|ID устройства|Идентификатор устройства)\s*[:：]?\s*(\d{1,10})\s+HEX\s*[:：]/i);
 requireThat(!pair||Number(pair[1])===parseInt(matches[0],16),'На странице HEX расходится с Device ID. Проверьте карточку.');
 return matches[0];
}
function usingLocalReader(){
 const l=window.location;
 return ['127.0.0.1','localhost'].includes(l?.hostname)&&l.protocol==='http:';
}
const rubetekUrl=sn=>'https://devices.rubetek.com/sn/'+getSN(sn);
function hexMode(){
 if(bridge)return 'Запрос с iPhone';
 if(usingLocalReader())return 'Локальный обработчик Windows';
 if(window.location?.protocol==='https:')return 'Через сервер ПНР';
 return 'Открыт HTML-файл. Если браузер не разрешит прочитать сайт, запустите Start-HEX.cmd из распакованного архива Windows и импортируйте таблицу.';
}
async function fetchRubetek(sn){
 sn=getSN(sn);
 if(bridge){
   let data;
   try{data=await bridge.postMessage({op:'hex',sn});}catch(e){throw Error(e?.message||String(e));}
   return rubetekHex(data,sn);
 }
 const local=usingLocalReader(),remote=window.location?.protocol==='https:';
 const controller=new AbortController(),timer=setTimeout(()=>controller.abort(),19000);
 let response,html;
 try{
   response=await fetch(local?'/rubetek/'+sn:remote?'/api/hex':rubetekUrl(sn),{
    ...(remote?{method:'POST',body:JSON.stringify({sn}),headers:{'X-DeviceScanner':'1','Content-Type':'application/json',Authorization:'Bearer '+(account?.token||'')}}:
     {headers:local?{'X-DeviceScanner':'1'}:{}}),
    credentials:'omit',cache:'no-store',redirect:remote||local?'error':'follow',referrerPolicy:'no-referrer',signal:controller.signal});
   html=await response.text();
 }catch(e){
   if(e?.name==='AbortError')throw Error('Запрос Rubetek превысил 19 секунд. Проверьте интернет.');
   if(local||remote)throw Error('Нет связи с обработчиком. Проверьте, что программа на компьютере запущена.');
   throw Error('Браузер не смог прочитать карточку Rubetek из файла. Проверьте сеть или откройте приложение через Start-HEX.cmd.');
 }finally{clearTimeout(timer);}
 if(!response.ok){
   if(response.status===401)throw Error('Войдите на сервер ПНР заново.');
   if(response.status===404)throw Error('Rubetek не нашёл карточку. Проверьте 16 цифр номера.');
   if(response.status===429)throw Error('Rubetek ограничил частоту запросов. Повторите позже.');
   if(response.status===504)throw Error('Запрос Rubetek превысил время ожидания. Проверьте интернет.');
   if(response.status===502)throw Error('Обработчик не смог связаться с Rubetek. Проверьте сеть, дату и сертификат.');
   throw Error('Запрос Rubetek завершился с HTTP '+response.status+'.');
 }
 requireThat(html.length<2000000,'Слишком большой ответ Rubetek.');
 return rubetekHex(html,sn);
}
function rubetekCard(sn){
 return '<a class="hexLink" href="'+rubetekUrl(sn)+'" rel="noopener noreferrer" target="_blank">Открыть карточку Rubetek</a>';
}
function manualHex(sn,el){
 if(bridge||$('sn')!==el)return;
 const area=$('hexHelp'); if(!area)return;
 area.innerHTML=rubetekCard(sn)+'<p>Если карточка открывается, скопируйте её текст целиком и вставьте ниже. Можно вписать сам HEX в поле выше.</p>'+
  '<label>Текст карточки<textarea id="hexPaste" rows="3" maxlength="18000" placeholder="Device ID … HEX …"></textarea></label>';
 $('hexPaste').oninput=()=>{
   if($('sn')!==el||getSN(val('sn'))!==sn)return;
   try{
     const found=rubetekHex(val('hexPaste'),sn);
     $('hex').value=found;$('reason').textContent='HEX прочитан. Сверьте номер и сохраните слот.';
   }catch(e){$('reason').textContent=e.message;}
 };
}
function hexQueue(t,demo=false){
 const targets=[],orphan=[];
 const pending=t.rows.filter(r=>!r.hex&&bound(r));
 const handled=new Set();
 for(const r of pending){
   if(handled.has(r.n))continue;
   const related=r.block?t.rows.filter(a=>a.block===r.block):[r];
   const missing=related.filter(a=>!a.hex);
   missing.forEach(a=>handled.add(a.n));
   const bases=related.filter(a=>a.sn);
   const base=bases[0];
   if(bases.length!==1||!/^\d{16}$/.test(base.sn)||(demo&&base.sn.startsWith('990'))||
      (related.length>1&&(base.type!=='АМР'||model(base.sn)!==62))){
     orphan.push(...missing.map(a=>a.n));continue;
   }
   targets.push({n:base.n,sn:base.sn,existing:base.hex,block:related.length>1,slots:missing.map(a=>a.n)});
 }
 return {targets,orphan,missing:pending.length,count:targets.reduce((a,b)=>a+b.slots.length,0)};
}
function updatedHexRows(t,task,value){
 const r=t.rows.find(x=>x.n===task.n);
 requireThat(r&&r.sn===task.sn,'Изменился слот. Повторите проверку.');
 const hex=hexValue(value);
 requireThat(hex,'Не удалось получить HEX.');
 let proposed;
 if(task.block)proposed=resolveBlock(t,r,hex);
 else{
   requireThat(!r.hex,'В слоте уже есть HEX.');
   const updated={...r,hex};validateUnique(t,updated,r.n);proposed=[updated];
 }
 const changes=new Map(proposed.filter(x=>task.slots.includes(x.n)).map(x=>[x.n,x]));
 requireThat(changes.size===task.slots.length,'Изменился состав блока.');
 return t.rows.map(x=>changes.get(x.n)||x);
}
async function lookup(){
 const sn=getSN(val('sn')),el=$('sn'),target=$('hex'),before=target.value;
 if(val('sn')!==sn){el.value=sn;$('type').value=identify(sn);}if($('hexHelp'))$('hexHelp').innerHTML='';
 requireThat(!currentSite()?.demo||!sn.startsWith('990'),'Для демо-номеров запрос отключён.');
 $('reason').textContent='Запрос в Rubetek…';
 try{
   const hex=await fetchRubetek(sn);
   if($('sn')!==el||val('sn')!==sn||target.value!==before)return;
   target.value=hex;$('reason').textContent='HEX получен. Проверьте его перед сохранением.';
 }catch(e){if($('sn')===el&&val('sn')===sn){$('reason').textContent=e.message;manualHex(sn,el);}}
}
function refreshHex(){
 const t=current(),s=currentSite(),q=hexQueue(t,s.demo);
 const back=()=>go('table');
 if(!q.count){
   show('Обновление HEX',()=>'<p>'+(q.missing?'Нет подходящих серийных номеров. Проверьте привязки и базу АМР-4. Сетевые запросы учебных номеров отключены.':'Все привязки заполнены. Свободные слоты не требуют обновления.')+'</p>'+btn('back','К таблице',back,'btn soft'));return;
 }
 const requests=new Set(q.targets.filter(x=>!x.existing).map(x=>x.sn));
 show('Обновление HEX',()=>'<b>'+E(s.name)+' · '+E(title(t))+'</b>'+
    '<div class="hint">Слотов к обновлению · '+q.count+'<br>Запросов в Rubetek · '+requests.size+'</div>'+
    '<p>'+E(hexMode())+'</p><p>На devices.rubetek.com будут отправлены только заводские серийные номера. Для частей АМР-4 используется адрес базы. Заполненные HEX сохранятся.</p>'+
    (q.orphan.length?'<p>Пропущены слоты без подходящей базы или номера · '+E(slotText(q.orphan))+'</p>':'')+
    btn('refresh','Обновить HEX',startJob,'btn primary')+btn('','Отмена',closeSheet,'btn soft'));
 async function startJob(){
   let stop=false,total=0,done=0,failedSlot;
   const failures=[],cache=new Map(),before=JSON.stringify(db);
   let snapshot=JSON.stringify(t.rows);
   const cancel=()=>{stop=true;$('hexState').textContent='Остановка после текущего запроса…';};
   show('Обновление HEX',()=>'<div class="hint" role="status" id="hexState">Подготовка…</div>'+
    '<p>Готовые адреса сохраняются после каждого устройства.</p>'+btn('','Остановить',cancel,'btn soft'),undefined,cancel);
   const sameTable=()=>current()===t&&currentSite()===s&&JSON.stringify(t.rows)===snapshot;
   for(const task of q.targets){
     if(stop||!sameTable())break;
     $('hexState').textContent='Слот '+task.n+' · обработано '+done+' из '+q.count;
     try{
       let hex=task.existing||cache.get(task.sn);
       if(!hex){
         if(!bridge&&window.navigator?.onLine===false){failures.push('Нет интернета. Оставшиеся слоты можно обновить позже.');break;}
         try{hex=await fetchRubetek(task.sn);}
         catch(e){
           failedSlot??=task.n;failures.push('Слот '+task.n+' · '+e.message);
           if(/Проверьте сеть|связаться|Запрос Rubetek|с обработчиком|частоту запросов|Войдите на сервер/i.test(e.message))break;
           continue;
         }
         cache.set(task.sn,hex);
       }
       if(!sameTable()||stop)break;
       const prior=t.rows;
       const updated=updatedHexRows(t,task,hex);
       t.rows=updated;
       try{await persist();}catch{t.rows=prior;failures.push('Ошибка локального сохранения. Обновление остановлено.');break;}
       snapshot=JSON.stringify(t.rows);
       total+=task.slots.length;old=before;
     }catch(e){failures.push('Слот '+task.n+' · '+e.message);}
     finally{done+=task.slots.length;}
     if(!stop&&done<q.count)await delayMs(200);
   }
   if(current()!==t)return;
   go('table');
   show(stop?'Обновление остановлено':'Результат обновления',()=>'<div class="hint">Сохранено HEX · '+total+' из '+q.count+
     '<br>Осталось без HEX · '+summary(t).pending+'</div>'+failures.map(m=>'<p>'+E(m)+'</p>').join('')+
     (failedSlot?btn('edit','Проверить слот '+failedSlot,()=>editor(t.rows.find(r=>r.n===failedSlot)),'btn soft'):'')+btn('tick','К таблице',closeSheet,'btn primary'));
 }
}
