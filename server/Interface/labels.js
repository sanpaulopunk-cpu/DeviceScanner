'use strict';
const qrModes={'':'Без QR',sn:'Серийный номер',hex:'HEX',dev_type:'dev_type',pair:'HEX + dev_type',text:'Текст или ссылка',template:'Свой шаблон'};
function rowDevType(r){
 const amr=AMR.find(a=>a[0]===r.type);
 if(amr)return amr[2];
 if(/^МДА-201-[123] №\d+$/i.test(r.type))return 87;
 const mda={'МДА-201-1ДР':91,'МДА-201-2ДР':93,'МДА-201-3ДР':92};
 if(Object.hasOwn(mda,r.type))return mda[r.type];
 if(/^\d{16}$/.test(r.sn))return LOCAL_CODES[model(r.sn)]??'';
 return '';
}
function qrControls(settings,update){
 const mode=settings.qr;
 if(!mode)return '';
 return (['text','template'].includes(mode)?
  '<label>Данные QR<textarea id="qrSource" rows="3" maxlength="800" placeholder="'+(mode==='text'?'Текст или https://…':'https://example.org/{HEX}?type={dev_type}')+'">'+E(settings.qrText)+'</textarea></label>'+
  (mode==='template'?'<p>Нажмите поле для вставки. Значения подставляются для каждого слота.</p><div class="lpOptions">'+
   ['HEX','dev_type','sn','slot','section','floor','group','type','site','table'].map(key=>btn('','{'+key+'}',()=>{
     const box=$('qrSource');box.setRangeText('{'+key+'}',box.selectionStart,box.selectionEnd,'end');settings.qrText=box.value;update();
   },'lpChip')).join('')+'</div>':''):'')+
   '<details class="qrInspect"><summary>Что записано в QR</summary><div id="qrDetail"></div></details>';
}
const labelFields={
 dev_type:'dev_type',
 section:'№ секции',floor:'№ этажа',slot:'№ слота',sn:'Серийный номер',hex:'Серийный номер HEX',
 type:'Тип УСО',group:'Группа',groupNo:'№ группы',table:'Имя ППК / КС',kind:'Вид прибора',site:'Объект',custom:'Свой текст'
};
const labelSizes={'30×15':[30,15],'25×15':[25,15],'20×20':[20,20],'40×20':[40,20],'70×40':[70,40]};
const labelPresets=[
 ['Секция · этаж · слот',[['section','floor','slot']]],
 ['Адрес и номера',[['section','floor','slot'],['sn'],['hex']]],
 ['Слот · тип · группа',[['slot','type','group']]],
 ['Серийный и HEX',[['sn'],['hex']]],
 ['Очистить',[]]
];
function labelSettings(saved){
 const lines=saved?.lines??labelPresets[0][1];
 return {
   lines:Array.from({length:4},(_,i)=>Array.isArray(lines[i])?[...new Set(lines[i].filter(key=>Object.hasOwn(labelFields,key)))]:[]),
   separator:typeof saved?.separator==='string'?saved.separator.slice(0,8):'.',
   size:Object.hasOwn(labelSizes,saved?.size)?saved.size:'30×15',
   qr:Object.hasOwn(qrModes,saved?.qr)?saved.qr:'',
   qrText:typeof saved?.qrText==='string'?saved.qrText.slice(0,800):'',
   density:[1,2,3,4,5].includes(saved?.density)?saved.density:3,
   custom:typeof saved?.custom==='string'?saved.custom.slice(0,75):''
 };
}
function labelData(s,t,r,settings){
 const values={dev_type:rowDevType(r),section:t.section,floor:t.floor,slot:String(r.n),sn:r.sn,hex:r.hex,type:r.type,
   group:t.groups.find(g=>g.n===r.g)?.name,groupNo:r.g?String(r.g):'',table:t.name,
   kind:t.kind,site:s.name,custom:settings.custom};
 const missing=new Set();
 function part(key){
   const v=txt(values[key]);
   if(!v)missing.add(labelFields[key]);
   return v;
 }
 const lines=settings.lines.map(line=>line.map(part).filter(Boolean).join(settings.separator)).filter(Boolean);
 let qr='';
 if(settings.qr==='pair')qr=JSON.stringify({HEX:part('hex'),dev_type:Number(part('dev_type'))});
 else if(settings.qr==='text')qr=settings.qrText;
 else if(settings.qr==='template')qr=settings.qrText.replace(/\{(HEX|hex|dev_type|sn|slot|section|floor|group|groupNo|type|site|table|kind|custom)\}/g,(_,k)=>part(k==='HEX'?'hex':k));
 else if(settings.qr)qr=part(settings.qr);
 let problem='';
 if(missing.size)problem='Нет данных для печати. Заполните или уберите поля «'+[...missing].join('», «')+'».';
 else if(settings.qr&&!qr.trim())problem='Введите текст, ссылку или шаблон QR.';
 else if(enc.encode(qr).length>500)problem='Сократите данные QR до 500 байт.';
 else if(!qr&&!lines.length)problem='Добавьте поле или QR-код.';
 else if(qr&&settings.qr==='sn'&&!/^\d{16}$/.test(qr))problem='Для QR нужен заводской номер из 16 цифр.';
 else if(qr&&settings.qr==='hex'&&!/^[0-9a-f]{1,8}$/i.test(qr))problem='Для QR нужен корректный HEX.';
 return {lines,qr,problem};
}
// Both print targets receive the exact preview bitmap. No implicit serial number or QR.
function paintLabel(canvas,doc,size,scale=24){
 const [mmW,mmH]=size==='20×14'?[20,14]:labelSizes[size],w=canvas.width=mmW*scale,h=canvas.height=mmH*scale;
 const ctx=canvas.getContext('2d');
 ctx.fillStyle='#fff';ctx.fillRect(0,0,w,h);ctx.fillStyle='#000';
 const pad=Math.round(h*.06),usable=h-pad*2;
 let start=pad;
 if(doc.qr&&!doc.problem){
   const q=new LabelQR(0,0);q.addData(doc.qr);q.make();
   const count=q.getModuleCount();
   const minSize=(count+8)*2*scale/8;
   const limit=doc.lines.length?Math.min(usable,w*.7,Math.max(w*.45,minSize)):usable;
   if(limit<minSize){doc.problem='QR слишком плотный. Сократите текст, уберите строки или выберите больший размер.';return true;}
   const modulePx=Math.floor(limit/(count+8)),side=(count+8)*modulePx;
   const x=doc.lines.length?0:Math.floor((w-side)/2),y=Math.floor((h-side)/2);
   for(let i=0;i<count;i++)for(let j=0;j<count;j++)if(q.isDark(i,j)){
     ctx.fillRect(x+(j+4)*modulePx,y+(i+4)*modulePx,modulePx,modulePx);
   }
   start=side;
 }
 const width=w-start-pad;
 ctx.textAlign='center';ctx.textBaseline='middle';
 const lineHeight=usable/Math.max(1,doc.lines.length);
 let tiny=false;
 doc.lines.forEach((text,i)=>{
   let font=Math.min(6*scale,Math.floor(lineHeight*.72));
   ctx.font='bold '+font+'px sans-serif';
   font=Math.max(1,Math.floor(font*Math.min(1,width/Math.max(ctx.measureText(text).width,1))));
   if(font<scale)tiny=true;
   ctx.font='bold '+font+'px sans-serif';
   ctx.fillText(text,start+width/2,pad+(i+.5)*lineHeight,width);
 });
 return tiny;
}
const sheetSize='70×40';
function sheetPages(rows,chosen){
 const set=new Set(chosen);
 const list=rows.filter(r=>set.has(r.n)).sort((a,b)=>a.n-b.n);
 const pages=[];
 for(let i=0;i<list.length;i+=10)pages.push(list.slice(i,i+10));
 return pages;
}
function paintSheet(canvas,docs,make=()=>document.createElement('canvas')){
 requireThat(docs.length<=10,'На листе помещается десять этикеток.');
 canvas.width=560;canvas.height=320;
 const ctx=canvas.getContext('2d');
 ctx.fillStyle='#fff';ctx.fillRect(0,0,560,320);
 let tiny=false;
 docs.forEach((doc,i)=>{
   if(doc.problem)return;
   const tile=make();
   tiny=paintLabel(tile,doc,'20×14',8)||tiny;
   ctx.save();
   ctx.translate((i%5+1)*112,Math.floor(i/5)*160);
   ctx.rotate(Math.PI/2);
   ctx.drawImage(tile,0,0);
   ctx.restore();
 });
 return tiny;
}
function printMenu(){
 const currentTable=current(), sample=!currentTable?.rows.length;
 const demo=sample?fresh().sites[0]:null;
 const t=sample?demo.tables[0]:currentTable,s=sample?demo:currentSite(),rows=t.rows;
 let settings=labelSettings(db.labelSettings),active=0;
 let r=rows.find(x=>x.hex&&x.sn)||rows.find(x=>x.hex)||rows[0];
 const fields=Object.keys(labelFields);
 const separators=[['.','Точка'],['+','Плюс'],['-','Дефис'],['/','Косая черта'],[' ','Пробел'],['','Слитно'],[' · ','По центру']];
 const prompt='Выберите строку и нажмите поля в нужном порядке. Повторное нажатие убирает поле.';
 let chosen=new Set(rows.slice(0,10).map(x=>x.n)),pageIndex=0;
 let target=printerState.mode==='ready'?'ble':'system';
 const isSheet=()=>settings.size===sheetSize;
 const pages=()=>sheetPages(rows,chosen);
 function pageItems(){return isSheet()?(pages()[pageIndex]||[]):[r];}
 function selectionPanel(){
   const list=pages(),items=pageItems();
   const changeSlots=rs=>{chosen=new Set(rs.map(x=>x.n));pageIndex=0;draw(sheet.scrollTop);};
   const movePage=delta=>{pageIndex+=delta;draw(sheet.scrollTop);};
   return '<section class="btCard"><div class="flex spread"><b>5 × 2 · по 20 × 14 мм</b><span class="pill blue">'+items.length+' / 10</span></div>'+
    '<p>70 мм поперёк ленты. Печатается показанный лист. Свободные ячейки остаются белыми.</p>'+
    '<div class="lpOptions">'+btn('','Все слоты',()=>changeSlots(rows),'lpChip')+btn('','Только с HEX',()=>changeSlots(rows.filter(x=>x.hex)),'lpChip')+btn('','Снять выбор',()=>changeSlots([]),'lpChip')+'</div>'+
    '<div id="batchSlots" class="batchGrid" aria-label="Слоты для печати">'+rows.map(x=>'<button type="button" aria-pressed="'+chosen.has(x.n)+'"'+tag(()=>{
       if(chosen.has(x.n))chosen.delete(x.n);else chosen.add(x.n);
       const updated=pages();
       pageIndex=chosen.has(x.n)?updated.findIndex(a=>a.includes(x)):Math.max(0,Math.min(pageIndex,updated.length-1));
       const offset=$('batchSlots').scrollTop;
       draw(sheet.scrollTop);$('batchSlots').scrollTop=offset;
    })+'>'+x.n+'</button>').join('')+'</div>'+
    '<div class="flex spread">'+(pageIndex?ib('back','Предыдущий лист',()=>movePage(-1)):'<span></span>')+
    '<span class="sub">Выбрано · '+chosen.size+' &nbsp; Лист '+(list.length?pageIndex+1:0)+' из '+list.length+'</span>'+
    (pageIndex+1<list.length?ib('forward','Следующий лист',()=>movePage(1)):'<span></span>')+'</div></section>';
 }
 function printerPanel(){
   return '<button type="button" class="btLink"'+tag(()=>printerMenu(()=>{
     if(printerState.mode==='ready')target='ble';
     draw();
   }))+'>'+ico('bluetooth')+'<span class="grow"><b>Bluetooth-принтер · B3S</b><span id="lpBTStatus" class="sub">'+E(printerStatus())+'</span></span>'+ico('forward')+'</button>'+
   '<div class="'+(target==='ble'?'grid':'')+'">'+select('lpTarget','Куда печатать',opt('system','Системная печать',target==='system')+opt('ble','Bluetooth · B3S',target==='ble'))+
   (target==='ble'?select('lpDensity','Плотность',[1,2,3,4,5].map(n=>opt(n,n,n===settings.density)).join('')):'')+'</div>';
 }
 function update(){
   const items=pageItems(),docs=items.map(item=>labelData(s,t,item,settings));
   const canvas=$('labelCanvas');
   const tiny=isSheet()?paintSheet(canvas,docs):paintLabel(canvas,docs[0],settings.size);
   if(settings.qr)$('qrDetail').innerHTML=docs.map((doc,i)=>'<p>Слот '+items[i].n+'</p><code>'+E(doc.problem||doc.qr)+'</code>').join('');
   const bad=docs.findIndex(x=>x.problem);
   const problem=!items.length?'Выберите слоты для листа.':bad>=0?'Слот '+items[bad].n+'. '+docs[bad].problem:
     target==='ble'&&printerState.mode!=='ready'?'Сначала подключите B3S через Bluetooth.':'';
   $('lpMessage').textContent=problem||(sample?'Пример на учебных данных. Для печати откройте таблицу со слотами.':tiny?'Мелкий текст. Проверьте читаемость на пробном листе.':'');
   $('lpMessage').hidden=!$('lpMessage').textContent;
   $('lpCaption').textContent=settings.size+' мм'+(settings.qr?' · QR '+qrModes[settings.qr]:'');
   canvas.setAttribute('aria-label',docs.map(d=>[...d.lines,...(d.qr?['QR '+d.qr]:[])].join(', ')).join(' / ')||'Пустая этикетка');
   $('lpSend').disabled=!!problem||sample||!!printerState.job;
   return {problem};
 }
 async function save(print){
   const data=update();
   if(print)requireThat(!data.problem&&!sample,data.problem||'Выберите таблицу со слотами.');
   requireThat(settings.lines.some(a=>a.length)||settings.qr,'Добавьте поле или QR-код.');
   const before=db.labelSettings;
   const src=$('labelCanvas');
   const size=settings.size;
   // Snapshot before the asynchronous iOS write so the submitted label cannot change.
   const useBLE=print&&target==='ble';
   const job=useBLE?niimBitmap(src,size):null;
   const png=print&&bridge&&!useBLE?src.toDataURL('image/png').split(',')[1]:null;
   saving=true;
   try{
     db.labelSettings=labelSettings(settings);
     await persist();
   }catch(e){db.labelSettings=before;throw e;}finally{saving=false;}
   if(old)old=JSON.stringify({...JSON.parse(old),labelSettings:db.labelSettings});
   if(!print){closeSheet();notify('Настройки печати сохранены');return;}
   if(!src?.isConnected)return;
   if(useBLE){
     $('lpSend').disabled=true;
     try{await directLabel(job,db.labelSettings.density);}
     finally{if(src.isConnected)update();}
   }else if(bridge){
     await bridge.postMessage({op:'print',png});
   }else{
     const [w,h]=labelSizes[size];
     $('pageLabelStyle').textContent='@page { size: '+w+'mm '+h+'mm; margin: 0; }';
     const out=document.createElement('canvas');
     out.width=src.width;out.height=src.height;
     out.style.width=w+'mm';out.style.height=h+'mm';
     out.getContext('2d').drawImage(src,0,0);
     $('printOnly').replaceChildren(out);
     window.print();
   }
 }
 function draw(pos=0){
   const line=settings.lines[active];
   const again=()=>draw(sheet.scrollTop);
   function changePart(key){
     if(line.includes(key))line.splice(line.indexOf(key),1);else line.push(key);
     again();
     if(key==='custom'&&line.includes('custom')&&!settings.custom)$('lpText').focus();
   }
   function move(i,delta){
     const a=i+delta;
     if(a<0||a>=line.length)return;
     [line[i],line[a]]=[line[a],line[i]];again();
   }
   show('Настройки печати',()=>'<div class="lpHead"><div class="lpPreview"><div class="lpCanvas"><canvas id="labelCanvas" role="img"></canvas></div>'+
     '<div><b id="lpCaption"></b><p>'+E(sample?'Учебный пример':title(t)+(isSheet()?' · лист '+(pageIndex+1)+' · '+pageItems().map(x=>x.n).join(', '):' · слот '+r.n))+'</p></div></div>'+
     '<div id="lpMessage" role="status" class="lpWarn"></div></div>'+
     printerPanel()+
     '<div class="grid">'+select('lpSize','Размер, мм',Object.keys(labelSizes).map(k=>opt(k,k,k===settings.size)).join(''))+
     select('lpQR','QR-код',Object.entries(qrModes).map(([k,name])=>opt(k,name,k===settings.qr)).join(''))+'</div>'+
     qrControls(settings,update)+
     (isSheet()?selectionPanel():!sample?select('labelRow','Слот для печати',rows.map(x=>opt(x.n,[x.n,x.type,x.hex||x.sn||'По плану'].filter(Boolean).join(' · '),r.n===x.n)).join('')):'')+
     '<div><h3>Текст на этикетке</h3><div class="lpOptions">'+labelPresets.map(([name,lines])=>
        btn('',name,()=>{settings=labelSettings({...settings,lines});active=0;again();},'lpChip')).join('')+'</div></div>'+
     '<div class="lpSep"><label>Разделитель<input id="lpSep" maxlength="8" value="'+E(settings.separator)+'" placeholder="Слитно"></label>'+
       '<div class="lpOptions">'+separators.map(([v,name])=>btn('',v.trim()||name,()=>{$('lpSep').value=v;settings.separator=v;update();},'lpChip')).join('')+'</div></div>'+
     '<h3>Состав этикетки</h3><p>'+prompt+'</p>'+
     '<div class="lpTabs">'+settings.lines.map((a,i)=>'<button type="button" aria-pressed="'+(active===i)+'"'+tag(()=>{active=i;again();})+'>Стр. '+(i+1)+'<small>'+a.length+'</small></button>').join('')+'</div>'+
     '<div class="lpOptions">'+fields.map(k=>'<button type="button" class="lpChip" aria-pressed="'+line.includes(k)+'"'+tag(()=>changePart(k))+'>'+
        (line.includes(k)?'<b>'+(line.indexOf(k)+1)+'</b> ':'')+E(labelFields[k])+'</button>').join('')+'</div>'+
     (settings.lines.some(a=>a.includes('custom'))?inp('lpText','Свой текст',settings.custom,'maxlength="75"'):'')+
     (line.length?'<div class="lpOrder">'+line.map((k,i)=>
       '<div class="flex"><span class="grow">'+(i+1)+'. '+E(labelFields[k])+'</span>'+
       (i?ib('back','Раньше · '+labelFields[k],()=>move(i,-1)):'')+
       (i<line.length-1?ib('forward','Позже · '+labelFields[k],()=>move(i,1)):'')+
       ib('close','Убрать · '+labelFields[k],()=>changePart(k))+'</div>').join('')+'</div>':'')+
     '<p>Пустые строки пропускаются. Шаблон сохраняется для всех таблиц. В системном окне проверьте бумагу и масштаб. Для B3S проверьте ширину установленной ленты.</p>'+
     '<div class="wfActions lpActions">'+btn('tick','Сохранить',()=>save(false),'btn soft')+
       '<button type="button" class="btn primary" id="lpSend"'+tag(()=>save(true))+'>'+ico('print')+(isSheet()?'Печать листа':'Печать')+'</button></div>',()=>{
       $('lpTarget').onchange=e=>{target=e.target.value;again();};
       if(target==='ble')$('lpDensity').onchange=e=>{settings.density=+e.target.value;};
       if(!sample&&!isSheet())$('labelRow').onchange=e=>{r=rows.find(x=>x.n===+e.target.value)||r;again();};
       $('lpQR').onchange=e=>{settings.qr=e.target.value;again();};
       if(['text','template'].includes(settings.qr))$('qrSource').oninput=e=>{settings.qrText=e.target.value;update();};
       $('lpSize').onchange=e=>{settings.size=e.target.value;again();};
       $('lpSep').oninput=e=>{settings.separator=e.target.value;update();};
       if(settings.lines.some(a=>a.includes('custom')))$('lpText').oninput=e=>{settings.custom=e.target.value;update();};
       update();sheet.scrollTop=pos;
     });
 }
 draw();
}
