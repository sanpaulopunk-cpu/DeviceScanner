// Lightweight DOM fixtures for view construction, navigation and storage paths.
// No browser engine or camera is required. Device tests are still necessary.
import fs from 'node:fs';
import assert from 'node:assert/strict';
const html=fs.readFileSync(new URL('../App/DeviceScanner.html',import.meta.url),'utf8');
const main=html.split('<script>')[1].split('</script>')[0];
function fixture(native) {
 const nodes=new Map(),events={},storage=new Map(),ops=[];
 const printJobs=[];
 const make=id=>({id,style:{},dataset:{},value:'',innerHTML:'',textContent:'',open:false,addEventListener(){},isConnected:true,setAttribute(k,v){this[k]=v;},
   getContext(){return {fillRect(){},fillText(){},save(){},translate(){},rotate(){},restore(){},drawImage(src){printJobs.push(src);},measureText(s){return {width:s.length*30};}};},
   toDataURL(){return 'data:image/png;base64,QUJD';},replaceChildren(child){this.output=child;},showModal(){this.open=true;},close(){this.open=false;},querySelectorAll(){return [];}});
 function el(id){if(!nodes.has(id))nodes.set(id,make(id));return nodes.get(id);}
 const document={createElement:make,getElementById:el,documentElement:make('doc'),addEventListener(k,f){events[k]=f;}};
 const localStorage={getItem:k=>storage.get(k),setItem:(k,v)=>storage.set(k,v)};
 const window={scrollTo(){},print(){ops.push('print');}};
 if(native)window.webkit={messageHandlers:{device:{async postMessage(msg){ops.push(msg.op);if(msg.op==="print")printJobs.push(msg);
 if(msg.op==='hex'){if(msg.sn.endsWith('9'))throw Error('Проверьте сеть.');return '<div>HEX: <span>00ABC5</span></div>';}return msg.op==='load'?'':true;}}}};
 const code=main+'\n return {go,home,show,editor,review,inventory,open:()=>sheet.open,closed:closeSheet,updateList,importRecords,scan,groupsDialog,printMenu,printerMenu,bleEvent,refreshHex,tableMenu,addMenu,wizard,siteList,toolsView,appearance,change,db:()=>db,newSite,newTable,rename,exportsDialog,handlers};';
 const app=new Function('window','document','localStorage','matchMedia','setTimeout',code)(window,document,localStorage,()=>({matches:false,addEventListener(){}}),(f,ms)=>ms===200?setImmediate(f):0);
 return {app,storage,ops,el,printJobs};
}
for (const native of [false,true]){
 const {app,el,ops,storage,printJobs}=fixture(native);
 await new Promise(r=>setImmediate(r));
 assert.match(el('main').innerHTML,/Сканировать/);
 for(const n of ['home','table','check','tools']) {
   app.go(n);
   assert.doesNotMatch(el('main').innerHTML,/undefined|NaN/);
   assert.equal(el('nav').innerHTML.match(/aria-current/g).length,1);
 }
 app.go('table');
 assert.equal(el('list').innerHTML.match(/class="row slot"/g).length,12);
 const keys=[...el('filters').innerHTML.matchAll(/data-go="(\d+)"/g)].map(x=>x[1]);
 app.handlers.get(keys[1])();
 assert.equal(el('list').innerHTML.match(/class="row slot"/g).length,2);
 el('labelRow').value='1';
 for(const fn of [app.editor,app.groupsDialog,app.addMenu,app.tableMenu,app.wizard,app.appearance,app.newTable,app.siteList,app.printMenu,app.newSite,app.exportsDialog]) {
    fn();assert.ok(app.open());assert.doesNotMatch(el('sheet').innerHTML,/undefined|NaN/);app.closed();
 }
 app.importRecords([{rf:{dev:[{serial:10,dev_type:3,name:'<script>bad</script>'}]}}]);
 assert.ok(el('main').innerHTML.includes('&lt;script&gt;bad'));
 app.go('home');app.newSite();
 el('name').value='Тест';
 const adds=Array.from(el('sheet').innerHTML.matchAll(/data-go="(\d+)"/g));
 app.handlers.get(adds.at(-1)[1])();
 await new Promise(r=>setImmediate(r));
 assert.equal(app.db().sites[1].name,'Тест');
 if(native){assert.deepEqual(ops,['load','save']);}
 else assert.equal(JSON.parse(storage.get('ds.ios.1')).sites.length,2);
}
console.log('View generation, filtering, form and storage mocks passed.');

// Walk both storage paths by clicking the actions registered by the generated HTML.
// Populate only the form elements read by this workflow, without a browser engine.
for (const native of [false,true]){
 const {app,el,ops,storage,printJobs}=fixture(native);
 await new Promise(r=>setImmediate(r));
 const dialog=el('sheet');
 let markup='';
 const decode=s=>s.replaceAll('&amp;','&').replaceAll('&quot;','"').replaceAll('&lt;','<').replaceAll('&gt;','>');
 Object.defineProperty(dialog,'innerHTML',{get:()=>markup,set(value){
   markup=value;
   for(const [,id,flags] of markup.matchAll(/<input type="checkbox" id="(uso_\d+)" ([^>]*)>/g))
      el(id).checked=flags.includes('checked');
   for(const [,id,content] of markup.matchAll(/<input id="([^"]+)" value="([^"]*)"/g)){
     el(id).value=decode(content);el(id).focus=()=>{};
   }
   for(const [,id,body] of markup.matchAll(/<select id="([^"]+)">([\s\S]+?)<\/select>/g)){
     const options=[...body.matchAll(/<option value="([^"]*)"( selected)?>/g)];
     el(id).value=decode((options.find(x=>x[2])||options[0])[1]);
   }
 }});
 const buttons=()=>[...markup.matchAll(/<button\b([^>]+)>([\s\S]*?)<\/button>/g)].map(([,attr,body])=>({
   text:decode(body.replace(/<[^>]*>/g,'')),attr,id:attr.match(/data-go="(\d+)"/)?.[1]
 }));
 function hit(name,index=0){
   const button=buttons().filter(b=>typeof name==='number'?b.attr.includes('data-slot="'+name+'"'):b.text===name||b.attr.includes('aria-label="'+name+'"'))[index];
   assert.ok(button?.id,'Missing enabled button '+name);
   return app.handlers.get(button.id)();
 }
 const input=(id,value)=>{const field=el(id);field.value=String(value);field.oninput?.({target:field});};
 const choose=(id,value)=>{input(id,value);const field=el(id);field.onchange?.({target:field});};
 app.wizard();
 input('to',4);
 hit('Настроить группы и слоты');
 hit('Очистить все слоты');hit('Очистить');
 input('wfN0','Коридор 1');
 input('wfS0','1-5, 9');
 hit('Сетка',1);
 assert.equal(buttons().filter(b=>b.attr.includes('data-slot')).length,250);
 assert.ok(buttons().find(b=>b.attr.includes('data-slot="1"')).attr.includes('disabled'));
 hit(8);hit(12);hit(250);hit(12);
 assert.equal(el('wfList').textContent,'8, 250');
 hit('Применить выбор');
 assert.equal(el('wfS1').value,'8, 250');
 hit('Заполнить пустые');
 assert.equal(el('wfS2').value,'6–7');
 assert.equal(el('wfS3').value,'10–11');
 input('wfS4','1-2');
 assert.throws(()=>hit('К плану этажей'),/двух групп/);
 input('wfS4','90-92');
 hit('К плану этажей');
 hit('Исключение');
 hit('Настроить этаж');
 choose('wfCount',2);
 hit('Уменьшить');
 input('wfN0','Вестибюль');
 hit('Группа');
 input('wfN2','МГН');input('wfS2','40, 42');
 hit('Сохранить исключение');
 assert.match(markup,/кв1 – кв2/);
 assert.match(markup,/кв3 – кв6/);
 assert.match(markup,/кв7 – кв10/);
 hit('Исключение');choose('wfFloor',3);hit('Настроить этаж');
 hit('Удалить группу 2');
 hit('Сохранить исключение');
 hit('Параметры');
 input('from',2);
 hit('К плану этажей');
 assert.match(markup,/Только расчёт/);
 hit('Параметры');input('from',1);hit('К плану этажей');
 hit('Создать таблицы');
 await new Promise(r=>setImmediate(r));
 const tables=app.db().sites[0].tables.slice(3);
 assert.equal(tables.length,4);
 assert.deepEqual(tables[0].groups.map(g=>g.name),['Вестибюль','Холл','МГН','кв1','кв2']);
 assert.deepEqual(tables[0].rows.filter(r=>r.g===3).map(r=>r.n),[40,42]);
 assert.deepEqual(tables[1].groups.map(g=>g.name),['Коридор 1','Холл','кв3','кв4','кв5','кв6']);
 assert.deepEqual(tables[1].rows.filter(r=>r.g===2).map(r=>r.n),[8,250]);
 assert.deepEqual(tables[2].groups.map(g=>g.name),['Коридор 1','кв7','кв8','кв9','кв10']);
 assert.equal(tables[3].groups[2].name,'кв11');
 if(native)assert.deepEqual(ops,['load','save']);
 else assert.deepEqual(JSON.parse(storage.get('ds.ios.1')).sites[0].tables.slice(3),tables);
 // Reuse just the plan of a table, and cancel a slot edit without changing the data.
 app.wizard();choose('wfSource',tables[0].id);hit('Настроить группы и слоты');
 assert.equal(el('wfN2').value,'МГН');assert.equal(el('wfS2').value,'40, 42');
 hit('Сетка',2);hit(40);hit('Отмена');assert.equal(el('wfS2').value,'40, 42');
 hit('К плану этажей');hit('Исключение');hit('Настроить этаж');hit('Сохранить исключение');
 hit('Исключение');hit('Настроить этаж');hit('Вернуть типовой этаж');hit('Вернуть');
 assert.match(markup,/Исключений · 0/);
 assert.equal(app.db().sites[0].tables.length,7);
 const printed=app.db().sites[0].tables[0];
 app.db().table=printed.id;
 app.tableMenu();await app.handlers.get(buttons().find(b=>b.text.startsWith('Залить УСО')).id)();
 assert.doesNotMatch(markup,/Сверить по Wi-Fi/);
 await hit('Проба без прибора');
 assert.equal(el('usoCount').textContent,'Выбрано 8 из 8');
 hit('Снять все');assert.equal(el('usoCount').textContent,'Выбрано 0 из 8');
 el('uso_1').checked=true;el('uso_1').onchange();
 hit('Проверить выбор');
 assert.match(markup,/очищены все 12/);
 await hit('Выполнить пробу');assert.match(markup,/Проба завершена/);
 assert.equal(ops.some(x=>x.startsWith('uso')),false);
 app.closed();
 app.printMenu();
 assert.equal(el('labelCanvas')['aria-label'],'1.3.1');
 hit('+');assert.equal(el('labelCanvas')['aria-label'],'1+3+1');
 hit('Адрес и номера');
 const serial=printed.rows[0].sn,hex=printed.rows[0].hex;
 assert.equal(el('labelCanvas')['aria-label'],'1+3+1, '+serial+', '+hex);
 choose('lpQR','sn');choose('lpSize','20×20');
 assert.equal(el('labelCanvas')['aria-label'],'1+3+1, '+serial+', '+hex+', QR '+serial);
 choose('labelRow',3);assert.ok(el('lpSend').disabled);
 assert.match(el('lpMessage').textContent,/HEX/);
 choose('lpQR','');hit('Секция · этаж · слот');choose('labelRow',11);assert.equal(el('lpSend').disabled,false);
 assert.equal(el('labelCanvas')['aria-label'],'1+3+11');
 hit('Раньше · № слота');assert.equal(el('labelCanvas')['aria-label'],'1+11+3');
 await hit('Сохранить');assert.ok(!app.open());
 app.printMenu();assert.equal(el('labelCanvas')['aria-label'],'1+1+3');
 hit('Очистить');assert.ok(el('lpSend').disabled);
 hit('Серийный номер');hit('Серийный номер HEX');
 assert.equal(el('labelCanvas')['aria-label'],serial+'+'+hex);
 hit('Стр. 20');hit('Свой текст');input('lpText','Помещение 27');
 assert.equal(el('labelCanvas')['aria-label'],serial+'+'+hex+', Помещение 27');
 await hit('Печать');
 assert.equal(ops.at(-1),'print');
 if(native)assert.deepEqual(printJobs[0],{op:'print',png:'QUJD'});
 else{
   assert.equal(printJobs[0],el('labelCanvas'));
   assert.equal(el('printOnly').output.style.width,'20mm');
   assert.deepEqual(JSON.parse(storage.get('ds.ios.1')).labelSettings.lines,[['sn','hex'],['custom'],[],[]]);
 }
 app.closed();
 assert.equal(el('pageLabelStyle').textContent,'');
 app.db().table='';app.printMenu();assert.equal(el('lpSend').disabled,true);
 app.closed();
 app.db().table=printed.id;
 app.tableMenu();await app.handlers.get(buttons().find(b=>b.text.startsWith('Залить УСО')).id)();
 assert.doesNotMatch(markup,/Сверить по Wi-Fi/);
 await hit('Проба без прибора');
 assert.equal(el('usoCount').textContent,'Выбрано 8 из 8');
 hit('Снять все');assert.equal(el('usoCount').textContent,'Выбрано 0 из 8');
 el('uso_1').checked=true;el('uso_1').onchange();
 hit('Проверить выбор');
 assert.match(markup,/очищены все 12/);
 await hit('Выполнить пробу');assert.match(markup,/Проба завершена/);
 assert.equal(ops.some(x=>x.startsWith('uso')),false);
 app.closed();
 app.printMenu();hit('Секция · этаж · слот');choose('lpSize','70×40');
 assert.equal(el('labelCanvas').width,560);
 assert.equal(el('labelCanvas').height,320);
 hit('Все слоты');hit('Следующий лист');
 assert.match(el('labelCanvas')['aria-label'],/11/);
 hit('Снять выбор');assert.equal(el('lpSend').disabled,true);
 hit('Только с HEX');assert.equal(el('lpSend').disabled,false);
 await hit('Печать листа');
 if(!native)assert.equal(el('printOnly').output.style.width,'70mm');
 app.closed();app.printerMenu();
 assert.equal(el('btSearch').disabled,!native);
 if(native){
   await hit('Найти принтер');
   assert.equal(ops.at(-1),'bleStart');
   app.bleEvent({kind:'found',id:'simulated',name:'B3S',signal:-51});
   assert.match(el('btList').innerHTML,/B3S/);
   el('btList').onclick({target:{closest(){return {dataset:{printer:'simulated'}};}}});
   assert.equal(ops.at(-1),'bleConnect');app.bleEvent({kind:'ready',name:'B3S'});
   assert.match(el('btStatus').textContent,/Подключён/);
   assert.equal(el('btStop').textContent,'Отключить принтер');await app.handlers.get(buttons().find(b=>b.attr.includes('id="btStop"')).id)();assert.equal(ops.at(-1),'bleStop');app.closed();
   // One successful query followed by loss of connectivity. Only the first result is persisted.
   app.db().sites[0].demo=false;
   const pending=printed.rows.filter(r=>!r.hex&&r.sn);
   assert.equal(pending.length,2);
   pending[0].sn='9902250000000011';pending[1].sn='9902250000000019';
   app.refreshHex();await hit('Обновить HEX');
   assert.equal(printed.rows.find(r=>r.n===pending[0].n).hex,'00ABC5');
   assert.equal(printed.rows.find(r=>r.n===pending[1].n).hex,'');
   assert.match(markup,/Сохранено HEX · 1 из 2/);
   assert.deepEqual(ops.slice(-3),['hex','save','hex']);
 }
 app.closed();
}
console.log('Floor wizard, printing and device workflows passed with both storage mocks.');
