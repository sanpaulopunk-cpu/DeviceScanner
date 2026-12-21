'use strict';
const printerState={mode:'idle',name:'',note:'',found:new Map(),web:null,job:null,session:0};
function bluetoothUsable(){
 return !!bridge||!!(window.isSecureContext&&window.navigator?.bluetooth?.requestDevice);
}
function printerStatus(){
 if(!bluetoothUsable())return 'Web Bluetooth недоступен. Откройте файл в Chrome для Windows или используйте приложение iOS. В браузере может потребоваться HTTPS.';
 const b=printerState;
 return b.note||({idle:'Не подключён',search:'Поиск…',link:'Подключение…',ready:'Подключён · '+b.name})[b.mode];
}
function drawPrinterStatus(){
 const b=printerState;
 if(!sheet.open)return;
 if(sheet.innerHTML.includes('id="lpBTStatus"')){
   $('lpBTStatus').textContent=printerStatus();
   if($('lpTarget')?.value==='ble'&&b.mode!=='ready')$('lpSend').disabled=true;
 }
 if(!sheet.innerHTML.includes('id="btControls"'))return;
 $('btStatus').textContent=printerStatus();
 $('btSearch').disabled=!bluetoothUsable()||b.mode!=='idle'||!!b.job;
 $('btStop').hidden=b.mode==='idle';
 $('btStop').textContent=b.mode==='ready'?'Отключить принтер':'Отменить поиск';
 $('btStop').disabled=!!b.job;
 const found=[...b.found.entries()].sort((a,c)=>Number(/B3S/i.test(c[1].name))-Number(/B3S/i.test(a[1].name)));
 $('btList').innerHTML=found.map(([id,entry])=>'<button type="button" class="row" data-printer="'+E(id)+'" '+(b.mode==='idle'||b.mode==='search'?'':'disabled')+'><span class="tile">'+ico('print')+'</span><span class="grow"><b>'+E(entry.name)+'</b><span class="sub">'+E(entry.signal)+' dBm</span></span>'+ico('forward')+'</button>').join('');
}
function printState(mode,note='',name=''){
 const b=printerState;
 if(mode==='idle'){
   b.job?.fail(note||'Соединение прервано.');
   b.session++;
 }
 b.mode=mode;b.note=note;b.name=name;
 drawPrinterStatus();
}
function bleEvent(event){
 const b=printerState;
 if(event.kind==='data'){
   if(b.job)b.job.receive(Uint8Array.from(atob(event.data),s=>s.charCodeAt(0)));
   return;
 }
 if(event.kind==='found'){
   if(b.mode!=='search')return;
   b.found.set(event.id,{name:event.name,signal:event.signal});
   drawPrinterStatus();return;
 }
 if(event.kind==='ready')b.found.clear();
 printState(event.kind,event.note||'',event.name||'');
}
async function disconnectPrinter(){
 const b=printerState;
 b.found.clear();
 const web=b.web;b.web=null;
 if(web?.device?.gatt?.connected)web.device.gatt.disconnect();
 if(bridge)await bridge.postMessage({op:'bleStop'});
 printState('idle','Принтер отключён.');
}
async function searchPrinters(){
 const b=printerState;
 if(!bluetoothUsable()||b.mode!=='idle'||b.job)return;
 b.found.clear();printState('search',bridge?'Ищем B3S поблизости…':'Выберите B3S в окне браузера.');
 if(bridge){
   try{await bridge.postMessage({op:'bleStart'});}catch(e){printState('idle',e.message);}
   return;
 }
 const token=++b.session;
 let device;
 try{
   // Some B3S firmware omits the service UUID from advertisements.
   device=await window.navigator.bluetooth.requestDevice({acceptAllDevices:true,optionalServices:[NIIM_SERVICE]});
   if(token!==b.session)return;
   printState('link','Проверка принтера '+(device.name||'Niimbot')+'…');
   b.web={device};
   device.addEventListener('gattserverdisconnected',()=>{
     if(token===b.session){b.web=null;printState('idle','Связь с принтером потеряна.');}
   },{once:true});
   const server=await device.gatt.connect();
   if(token!==b.session){server.disconnect();return;}
   const svc=await server.getPrimaryService(NIIM_SERVICE);
   const characteristic=await svc.getCharacteristic(NIIM_CHAR);
   const props=characteristic.properties;
   requireThat((props.notify||props.indicate)&&(props.write||props.writeWithoutResponse),'Принтер не поддерживает обмен Niimbot.');
   characteristic.addEventListener('characteristicvaluechanged',e=>{
     if(token!==b.session)return;
     const v=e.target.value;
     b.job?.receive(new Uint8Array(v.buffer,v.byteOffset,v.byteLength));
   });
   await characteristic.startNotifications();
   if(token!==b.session){server.disconnect();return;}
   b.web={device,characteristic};
   printState('ready','',device.name||'Niimbot B3S');
 }catch(e){
   if(token!==b.session)return;
   b.web=null;
   const note=!device&&e.name==='NotFoundError'?'Выбор отменён или принтер не найден.':
     ['NotAllowedError','SecurityError'].includes(e.name)?'Дайте браузеру доступ к Bluetooth и откройте страницу в отдельном окне.':
     'Подключение не удалось. Проверьте, что выбран B3S, включён Bluetooth и принтер свободен.';
   printState('idle',note);
   if(device?.gatt?.connected)device.gatt.disconnect();
 }
}
function printerMenu(back=closeSheet){
 const b=printerState;
 function exit(){
   if(b.mode==='search'||b.mode==='link')attempt(disconnectPrinter);
   back();
 }
 show('Bluetooth-принтер',()=>'<div id="btControls" class="btCard"><div class="flex"><span class="tile">'+ico('bluetooth')+'</span><div class="grow"><b>NIIMBOT B3S</b><p>203 dpi · до 72 мм</p></div></div>'+
   '<p role="status" id="btStatus"></p><button type="button" id="btSearch" class="btn primary"'+tag(searchPrinters)+'>'+ico('search')+'Найти принтер</button>'+
   '<button type="button" class="btn soft" id="btStop"'+tag(disconnectPrinter)+' hidden></button></div>'+
   '<div id="btList"></div><p>'+(bridge?'Выберите B3S в списке найденных устройств. Поиск длится 15 секунд.':'Браузер откроет системный список устройств Bluetooth LE. Выберите ваш B3S.')+' Если устройство занято, закройте другие приложения, использующие принтер.</p>'+
   btn('back',back===closeSheet?'Готово':'Вернуться к печати',exit,'btn soft'),()=>{
     $('btList').onclick=e=>{
       const id=e.target.closest('[data-printer]')?.dataset.printer;
       if(!bridge||!b.found.has(id)||!['idle','search'].includes(b.mode))return;
       printState('link','Подключение к '+b.found.get(id).name+'…');
       bridge.postMessage({op:'bleConnect',id}).catch(err=>printState('idle',err.message));
     };
     drawPrinterStatus();
   },exit);
}
async function sendNiimPacket(bytes){
 const b=printerState;
 requireThat(b.mode==='ready','Подключите B3S по Bluetooth.');
 if(bridge)return bridge.postMessage({op:'bleWrite',data:btoa(String.fromCharCode(...bytes))});
 const ch=b.web?.characteristic;
 requireThat(ch,'Потеряно соединение с B3S.');
 for(let i=0;i<bytes.length;i+=20){
   const block=bytes.slice(i,i+20);
   if(ch.properties.writeWithoutResponse){
     await ch.writeValueWithoutResponse(block);
     await delayMs(6);
   }else await ch.writeValueWithResponse(block);
 }
}
async function directLabel(job,density){
 const b=printerState;
 requireThat(b.mode==='ready'&&!b.job,'Подключите свободный B3S в разделе Bluetooth.');
 function progress(note){b.note=note;drawPrinterStatus();}
 const token=b.session;
 const session=niimSession(async packet=>{
   let timer;
   try{
     await Promise.race([sendNiimPacket(packet),new Promise((_,reject)=>{
       timer=setTimeout(()=>reject(Error('Истекло время отправки на B3S.')),6000);
     })]);
   }finally{clearTimeout(timer);}
 });
 b.job=session;
 progress('Готовим печать на '+b.name+'…');
 try{
   await session.print(job,density,progress);
   if(token===b.session)progress(b.name+' · печать подтверждена');
 }catch(e){
   if(token===b.session){
     try{await disconnectPrinter();}catch{}
   }
   throw e;
 }finally{b.job=null;drawPrinterStatus();}
}
