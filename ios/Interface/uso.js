'use strict';
// See DeviceScanner Android: PpkPickActivity, UsoConfigWriter and PpkProbe.
// The local AP endpoint and address are identical for the two table kinds.
const usoAddress=222, usoEndpoint='ws://192.168.4.1:80/v2';
const usoBase=n=>33447+12*(n-1);
const usoHex=value=>value.toString(16).toUpperCase();
const usoMasks={55:24832,183:24832,56:7168,184:7168,58:12,186:12,87:1292,91:1292,93:1292,92:1292,62:12,
 46:397,71:397,85:397,73:77,78:77,68:8252,69:8252,70:8252,53:12,86:12,36:270,49:270,67:270,54:24588,65:12,66:12};
function usoPlan(t){
 const devices=[],skipped=[],seen=new Set(),addresses=new Map(),numbers=new Map(),parts=new Map(),broken=new Map();
 for(const r of t.rows){
   requireThat(Number.isInteger(r.n)&&r.n>=1&&r.n<=250&&!seen.has(r.n),'Недопустимый или повторный номер слота.');
   seen.add(r.n);
   if(r.sn)numbers.set(r.sn,(numbers.get(r.sn)||0)+1);
   if(r.type==='АМР'&&r.block&&r.hex){
     try{
       requireThat(t.rows.filter(x=>x.block===r.block&&x.sn).length===1,'Несколько баз АМР-4.');
       for(const item of resolveBlock(t,r,r.hex))parts.set(item.n,item.hex);
     }catch(e){broken.set(r.block,e.message);}
   }
 }
 for(const r of t.rows){
   const code=hkey(r.hex||parts.get(r.n));
   if(code)addresses.set(code,(addresses.get(code)||0)+1);
 }
 for(const r of t.rows){
   try{
     if(broken.has(r.block))throw Error(broken.get(r.block));
     if(r.block&&!r.sn&&AMR.some(a=>a[0]===r.type)&&!parts.has(r.n))throw Error('Проверьте базу АМР-4');
     const hex=hexValue(r.hex||parts.get(r.n));
     requireThat(hex,bound(r)?'Нет HEX':'Свободный слот');
     requireThat(addresses.get(hkey(hex))===1,'Повтор HEX');
     if(r.sn){
       getSN(r.sn);
       requireThat(numbers.get(r.sn)===1,'Повтор серийного номера');
       const expected=identify(r.sn);
       requireThat(expected&&(!r.type||expected===r.type||(expected==='МДА'&&r.type.startsWith('МДА-'))),'Сверьте тип и заводской номер');
     }
     const type=rowDevType(r);
     requireThat(Number.isInteger(type)&&type>0,'Не определён dev_type');
     requireThat(Number.isInteger(r.g)&&r.g>=0&&r.g<=250&&(!r.g||t.groups.some(g=>g.n===r.g)),'Проверьте группу');
     const group=t.groups.find(g=>g.n===r.g);
     const full=String(r.n)+(r.type||identify(r.sn))+(group?.name||'');
     requireThat(!/[\u0000-\u001f\ud800-\udfff]/.test(full),'Проверьте символы имени');
     devices.push({n:r.n,serial:parseInt(hex,16),hex,type,group:r.g,mask:usoMasks[type]||0,name:full.slice(0,15),
       cut:full.length>15,derived:!r.hex});
   }catch(e){skipped.push({n:r.n,reason:e.message});}
 }
 return {devices,skipped};
}
function usoFields(d){
 return [[0,d.serial],[1,d.type],[3,d.group],[10,d.name.slice(0,8)],[11,d.name.slice(8,15)],...(d.mask?[[4,d.mask]]:[])];
}
function usoWrites(d){
 return [...Array.from({length:12},(_,k)=>[k,k<10?0:'']),...usoFields(d)].map(([k,value])=>[usoBase(d.n)+k,value]);
}
function usoValue(reply,request){
 const key=Object.hasOwn(request,'read')?'read':'write',reg=request[key];
 requireThat(reply&&typeof reply==='object'&&reply[key]===reg&&!Object.hasOwn(reply,key==='read'?'write':'read')&&
   (reply.addr===undefined||reply.addr===usoAddress),'Неожиданный ответ на регистр '+reg+'. Проверьте модель и формат протокола.');
 requireThat(reply.result===true,'Прибор не подтвердил регистр '+reg+'.');
 if(key==='read')requireThat(Object.hasOwn(reply,'value'),'Нет значения регистра '+reg+'.');
 return reply.value;
}
async function usoRead(io,reg){
 const req={addr:usoAddress,read:reg};
 return usoValue(await io.ask(req),req);
}
async function usoWrite(io,reg,value){
 const req={addr:usoAddress,write:reg,value};
 usoValue(await io.ask(req),req);
}
async function usoSnapshot(io,progress=()=>{}){
 const slots=[null];
 for(let n=1;n<=250;n++){
   const value=await usoRead(io,usoBase(n));
   requireThat(Number.isSafeInteger(value)&&value>=0&&value<=0xffffffff,'Слот '+n+' вернул неверный серийный номер.');
   slots.push(value);progress(n,250);
 }
 return slots;
}
function usoConflict(d,slots){
 const other=slots.findIndex((v,i)=>i!==d.n&&v===d.serial);
 return other>0?'HEX уже в слоте '+other:'';
}
async function usoTransfer(io,devices,slots,allowReplace,progress=()=>{}){
 requireThat(devices.length>0&&slots.length===251,'Нет слотов для записи.');
 const chosen=new Set(),serials=new Set();
 for(const d of devices){
   requireThat(!chosen.has(d.n)&&!serials.has(d.serial)&&d.n>=1&&d.n<=250&&Number.isInteger(d.n)&&
     d.serial>0&&d.serial<=0xffffffff&&Number.isInteger(d.serial)&&Number.isInteger(d.type)&&d.type>0&&
     Number.isInteger(d.group)&&d.group>=0&&d.group<=250&&!usoConflict(d,slots),'Противоречие в слоте '+d.n+'.');
   requireThat(!slots[d.n]||allowReplace,'Слот '+d.n+' занят.');
   chosen.add(d.n);serials.add(d.serial);
 }
 const verified=[],done=[];
 let active=0,started=false,locked=false,finished=false;
 try{
   const fresh=await usoSnapshot(io,(n,total)=>progress('Повторная сверка',n,total));
   requireThat(fresh.every((v,n)=>v===slots[n]),'После сверки изменился состав УСО. Проверьте прибор заново.');
   const total=devices.reduce((sum,d)=>sum+usoWrites(d).length,2);
   let count=0;
   started=true;
   try{
     await usoWrite(io,0,286331153);
     progress('Начало записи',++count,total);
     for(const d of devices){
       active=d.n;
       for(const [reg,value] of usoWrites(d)){
         await usoWrite(io,reg,value);
         progress('Запись слота '+d.n,++count,total);
       }
       done.push(active);
     }
     active=0;
   }finally{
     try{await usoWrite(io,0,0);locked=true;}catch{}
   }
   requireThat(locked,'Прибор не подтвердил закрытие записи.');
   finished=true;
   progress('Команды приняты',++count,total);
   for(const d of devices){
     active=d.n;
     for(const [offset,wanted] of usoFields(d)){
       const actual=await usoRead(io,usoBase(d.n)+offset);
       requireThat(actual===wanted,'Расхождение при чтении регистра '+(usoBase(d.n)+offset)+'.');
     }
     verified.push(d.n);
     progress('Контрольное чтение',verified.length,devices.length);
   }
   return verified;
 }catch(error){
   const status=!started?'Запись не начиналась.':finished?'Команды приняты. Итоговая сверка неполная.':
     'Запись прервана. Часть настроек могла измениться.'+(!locked?' Закрытие записи не подтверждено.':'');
   throw Error(status+' '+(active?'Слот '+active+'. ':'')+(error.message||error)+
     (started?' Полностью приняты слоты '+(slotText(done)||'—')+'. Проверены '+(slotText(verified)||'—')+'.':''));
 }
}
// The rehearsal has no network access. Only the serials are seeded when a file was opened.
function usoSimulator(entries=[]){
 let writing=false;
 const memory=new Map();
 for(const entry of entries)if(entry.i<250&&entry.hex)memory.set(usoBase(entry.i+1),parseInt(entry.hex,16));
 return {async ask(req){
   if(Object.hasOwn(req,'read'))return {read:req.read,value:memory.get(req.read)??0,result:true};
   if(req.write===0)writing=req.value===286331153;
   else if(writing)memory.set(req.write,req.value);
   else return {write:req.write,result:false};
   return {write:req.write,result:true};
 },close(){}};
}

// One outstanding request. Keep the same socket from the preview to the last read.
let usoNativeEvent=null;
function panelEvent(id,data,error){usoNativeEvent?.(id,data,error);}
function usoSocket(){
 const id=uid();
 let socket,closed=false,waiting=null,failReason='';
 const failed=msg=>{
   failReason=msg;
   if(waiting)waiting.end(Error(msg));
 };
 function send(data){
   if(bridge)return bridge.postMessage({op:'usoSend',id,data});
   socket.send(data);
 }
 function receive(raw){
   if(closed)return;
   try{
     requireThat(typeof raw==='string'&&raw.length<=4096,'Неизвестный ответ прибора.');
     const msg=JSON.parse(raw);
     if(Object.hasOwn(msg,'ping')&&!Object.hasOwn(msg,'result')){
       Promise.resolve(send('{"ping":0}')).catch(()=>failed('Потеряно соединение с прибором.'));
     }else if(waiting)waiting.end(null,msg);
     else failed('Получен лишний ответ. Повторите сверку.');
   }catch{failed('Прибор вернул неизвестный формат.');}
 }
 function wait(start,timeout){
   return new Promise((resolve,reject)=>{
     if(closed||waiting||failReason){reject(Error(failReason||'Проверьте соединение с прибором.'));return;}
     const job={end(err,data){
       if(waiting!==job)return;
       clearTimeout(timer);waiting=null;
       if(err)reject(err);else resolve(data);
     }};
     waiting=job;
     const timer=setTimeout(()=>failed('Нет ответа прибора. Проверьте Wi-Fi и разрешение локальной сети.'),timeout);
     try{Promise.resolve(start(job)).catch(()=>failed('Нет связи с ППК/КС. Проверьте подключение к Wi-Fi прибора.'));}
     catch{failed('Не удалось открыть WebSocket. Проверьте Wi-Fi и ограничения браузера.');}
   });
 }
 function close(){
   if(closed)return;
   closed=true;failed('Соединение закрыто.');
   if(bridge){
     if(usoNativeEvent===listener)usoNativeEvent=null;
     bridge.postMessage({op:'usoClose',id}).catch(()=>{});
   }else socket?.close();
 }
 function listener(from,data,error){
   if(id!==from)return;
   if(error)failed(error);else receive(data);
 }
 return {
   open:()=>wait(job=>{
     if(bridge){
       usoNativeEvent=listener;
       return bridge.postMessage({op:'usoOpen',id}).then(()=>job.end(null,true));
     }
     socket=new WebSocket(usoEndpoint);
     socket.onopen=()=>job.end(null,true);
     socket.onmessage=e=>receive(e.data);
     socket.onerror=socket.onclose=()=>failed('Нет связи с ППК/КС. Проверьте сеть прибора и доступ к ней.');
   },12000),
   ask(req){
     if(failReason&&!closed&&req.write===0&&req.value===0){
       // A late answer could look like a lock acknowledgement. Never claim success on this path.
       try{return Promise.resolve(send(JSON.stringify(req))).then(()=>{throw Error(failReason);});}
       catch{throw Error(failReason);}
     }
     return wait(()=>send(JSON.stringify(req)),6500);
   },close
 };
}

function usoMenu(){
 const t=current(),s=currentSite(),plan=usoPlan(t),q=hexQueue(t,s.demo);
 const target='<div><b>'+E(title(t))+'</b><p>'+E(s.name)+' · '+E(place(t))+'</p></div>';
 const excluded=plan.skipped.filter(r=>r.reason!=='Свободный слот');
 const skipInfo=excluded.length?'<details><summary>Проверить строки · '+excluded.length+'</summary>'+
    excluded.map(r=>'<p>№ '+r.n+' · '+E(r.reason)+'</p>').join('')+'</details>':'';
 const demo=s.demo||t.rows.some(r=>/^990\d{13}$/.test(r.sn)&&r.block?.startsWith('OFF-DEMO-'));
 const network=!demo&&(bridge||['file:','http:'].includes(window.location?.protocol));
 const preface=demo?'Учебный объект. Доступна только проба без подключения.':
   !network?'Для локальной сети прибора откройте приложение iOS или автономную страницу.':
   'Сначала обновите HEX при наличии интернета. Затем подключитесь в настройках Wi-Fi к своему ППК или КС. Сверка только читает слоты.';
 const empty=plan.skipped.length-excluded.length;
 let io,closed=false,busy=false,slots,sim,kind;
 function cancel(){
   if(busy){notify('Дождитесь окончания операции. Не отключайте Wi-Fi.');return;}
   closed=true;io?.close();closeSheet();
 }
 function status(phase,n,count){
   $('usoText').textContent=phase+' · '+n+' из '+count;
   $('usoBar').value=n/count;
 }
 function running(label){
   show(label,()=>target+'<div class="hint" role="status" id="usoText">Подключение…</div>'+
     '<progress id="usoBar" max="1" value="0"></progress><p>'+(sim?'Имитатор работает в памяти. Сетевых команд нет.':'Оставьте приложение открытым и сохраните подключение к Wi-Fi прибора.')+'</p>'+
     (!busy?btn('','Отмена',cancel,'btn soft'):''),undefined,cancel);
 }
 function finish(label,body){
   io?.close();busy=false;
   if(closed)return;
   closed=true;
   show(label,()=>target+'<div class="hint">'+E(body)+'</div>'+btn('back','К таблице',()=>go('table'),'btn soft'));
 }
 async function startCheck(training){
   if(io||closed)return;
   sim=training;
   kind=t.kind||val('usoKind');
   requireThat(['ППК','КС'].includes(kind),'Укажите, к какому прибору подключаетесь.');
   requireThat(sim||network,'В этом режиме доступна только проба.');
   running(sim?'Пробная сверка':'Чтение '+kind);
   try{
     io=sim?usoSimulator(panel?.entries):usoSocket();
     if(!sim)await io.open();
     slots=await usoSnapshot(io,(n,total)=>{if(!closed)status('Чтение слотов',n,total);});
     if(!closed)choose();
   }catch(e){finish('Сверка не завершена','Команды записи не отправлялись. '+(e.message||e));}
 }
 const activeTarget=()=>'<div class="hint'+(sim?'':' usoWarn')+'"><b>'+(sim?'ПРОБА · без связи с прибором':kind+' · Wi-Fi · 192.168.4.1')+'</b><br>'+
    (sim?(panel?'Исходные HEX из файла «'+E(panel.name)+'»':'Пустой виртуальный прибор'):'Проверьте сеть и прибор вручную. Модель и имя не считываются.')+'</div>';
 function choose(picked){
   const taken=slots.filter(Boolean).length;
   const rows=plan.devices.map(d=>{
     const prior=slots[d.n],conflict=usoConflict(d,slots),selected=picked?picked.includes(d):!prior;
     return '<label class="usoRow"><input type="checkbox" id="uso_'+d.n+'" '+(conflict?'disabled':selected?'checked':'')+'><span>'+
      '<b>№ '+d.n+' · '+E(d.name)+'</b>'+(d.cut?' · сокращено':'')+
      '<span class="sub'+(conflict||prior?' usoTaken':'')+'">'+E(conflict||(prior?'Занят · '+usoHex(prior)+' → '+d.hex:'Свободен → '+d.hex))+'</span>'+
      '<span class="sub">dev_type '+d.type+' · '+(d.group?'группа '+d.group:'без группы')+' · маска '+d.mask+(d.derived?' · HEX по базе':'')+'</span></span></label>';
   }).join('');
   const selected=()=>plan.devices.filter(d=>!usoConflict(d,slots)&&$('uso_'+d.n).checked);
   const count=()=>{$('usoCount').textContent='Выбрано '+selected().length+' из '+plan.devices.length;};
   const toggle=free=>{for(const d of plan.devices)$('uso_'+d.n).checked=!!free&&!slots[d.n]&&!usoConflict(d,slots);count();};
   function next(){
     const chosen=selected();requireThat(chosen.length,'Отметьте слоты для записи.');
     confirm(chosen);
   }
   show(sim?'Проба · выбор слотов':'Выбор слотов',()=>target+activeTarget()+
    '<p>Занято в приборе '+taken+' из 250. Для полной перезаписи занятого слота отметьте его вручную. Слоты с повтором HEX недоступны.</p>'+
    '<div class="usoActions">'+btn('','Свободные',()=>toggle(true),'btn soft')+btn('','Снять все',()=>toggle(false),'btn soft')+'</div>'+
    '<div class="usoList">'+rows+'</div><b id="usoCount" role="status"></b>'+
    btn('forward','Проверить выбор',next,'btn primary'),()=>{
      for(const d of plan.devices)$('uso_'+d.n).onchange=count;
      count();
    },cancel);
 }
 function confirm(chosen){
   const occupied=chosen.filter(d=>slots[d.n]),list=slotText(chosen.map(d=>d.n));
   const replacements=occupied.map(d=>'<p>№ '+d.n+' · '+usoHex(slots[d.n])+' → '+d.hex+'</p>').join('');
   const permission='<label class="usoRow"><input id="usoConsent" type="checkbox"><span>Проверил прибор и слоты, сохранил резервную копию. Подтверждаю полную очистку выбранных слотов.</span></label>';
   async function run(){
     if(busy||closed)return;
     requireThat(sim||$('usoConsent').checked,'Сначала проверьте прибор и подтвердите очистку.');
     requireThat(currentSite()===s&&current()===t&&JSON.stringify(usoPlan(t))===JSON.stringify(plan),'Таблица изменилась. Повторите сверку.');
     busy=true;
     running(sim?'Проба записи':'Запись УСО');
     try{
       const done=await usoTransfer(io,chosen,slots,occupied.length>0,status);
       finish(sim?'Проба завершена':'Сверка пройдена',(sim?'Данные записаны только в память имитатора. ':'Прибор подтвердил запись. ')+
        'Проверены '+done.length+' слотов по данным чтения · '+slotText(done)+'.'+(sim?'':' Перед вводом в работу сверьте конфигурацию и реакции в штатном интерфейсе.'));
     }catch(e){finish(sim?'Ошибка пробы':'Требуется проверка',(e.message||String(e))+(sim?'':' Сверьте прибор перед повтором.'));}
   }
   show(sim?'Проба · подтверждение':'Подтвердите запись',()=>target+activeTarget()+
    '<b>К записи · '+chosen.length+'</b><p>Слоты '+E(list)+'</p>'+
    (occupied.length?'<div class="hint usoWarn"><b>Перезапись занятых · '+occupied.length+'</b>'+replacements+'</div>':'')+
    '<p>У каждого выбранного слота будут очищены все 12 регистров, включая реакции и события. Запишутся HEX, тип, номер группы, имя и стандартная маска Android. Остальные слоты и таблица зон сохранятся. Автоматического отката нет.</p>'+
    (sim?'':permission)+btn('panel',sim?'Выполнить пробу':'Очистить и записать в '+kind,run,sim?'btn primary':'btn danger')+
    btn('back','К выбору слотов',()=>choose(chosen),'btn soft'),undefined,cancel);
 }
 show('Залить УСО',()=>target+metrics([[plan.devices.length,'Готово'],[excluded.length,'Проверить'],[empty,'Пусто']])+
   skipInfo+(q.count?btn('refresh','Обновить HEX · '+q.count,refreshHex,'btn soft'):'')+
   (!t.kind?select('usoKind','Тип прибора',opt('','Выберите тип')+opt('ППК','ППК')+opt('КС','КС')):'')+
   '<p>'+preface+'</p>'+(plan.devices.length?
   ((network?btn('panel','Сверить по Wi-Fi',()=>startCheck(false),'btn primary'):'')+
   btn('check','Проба без прибора',()=>startCheck(true),'btn soft')+'<p class="note">'+(panel?'Для пробы используются HEX из открытого файла «'+E(panel.name)+'».':'Проба использует пустой виртуальный прибор. В разделе «Проверка» можно сначала открыть выгрузку ППК или КС.')+'</p>'):
   '<div class="hint">Пока нет готовых УСО. Проверьте номера и HEX.</div>'));
}

