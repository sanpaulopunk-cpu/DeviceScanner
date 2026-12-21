'use strict';
function wizard(){
 const s=currentSite();if(!s)return newSite();
 const p={section:'1',kind:'ППК',from:1,to:3,first:1,prefix:'кв',typical:initialLayout(),overrides:{}};
 let configured=false;
 const num='inputmode="numeric"';
 const footer=body=>'<div class="wfActions">'+body+'</div>';
 const label=(step,info)=>'<div class="wfStep"><span>'+step+' / 3</span>'+E(info)+'</div>';
 function settings(){
   const presets=s.tables.filter(t=>t.groups.length>0);
   show('Мастер этажей',()=>label(1,s.name)+
     '<div class="grid">'+select('kind','Прибор',opt('ППК','ППК',p.kind==='ППК')+opt('КС','КС',p.kind==='КС'))+
     inp('section','Секция',p.section,'maxlength="25"')+
     inp('from','Создать с этажа',p.from)+inp('to','По этаж включительно',p.to)+
     inp('first','№ первой квартиры на 1-м этаже',p.first,num)+inp('prefix','Приписка к номеру',p.prefix,'maxlength="30"')+'</div>'+
     '<p class="hint">Счёт квартир идёт с 1-го этажа. Если начать таблицы выше, нижние этажи всё равно учитываются. Для них тоже можно задать исключения.</p>'+
     (!configured&&presets.length?select('wfSource','Группы и слоты типового этажа',opt('','Настроить вручную')+
       presets.map(t=>opt(t.id,'Из таблицы · '+title(t))).join(''))+
       '<p>Из таблицы копируются только группы и их слоты. Устройства и строки без группы остаются в исходной таблице.</p>':'')+
     footer(btn('group',configured?'К плану этажей':'Настроить группы и слоты',()=>{
       const run=wizardParams(Object.fromEntries(['section','kind','from','to','first','prefix'].map(k=>[k,val(k)])),s.tables);
       Object.assign(p,run);
       if(configured)return overview();
       const source=presets.length&&presets.find(t=>t.id===val('wfSource'));
       p.typical=source?layoutFromTable(source):initialLayout();
       edit(null,settings);
     },'btn primary')),undefined,configured?overview:closeSheet);
 }
 function flatLabel(f){
   return f.count?f.prefix+f.base+(f.count>1?' – '+f.prefix+(f.base+f.count-1):''):'Без квартир';
 }
 function overview(){
   const floors=floorPlans(p,s.tables), included=floors.filter(f=>f.included);
   const exceptions=floors.filter(f=>f.special);
   let total=0;
   const summaries=floors.map(f=>{
     let text,problem=false;
     try{
       const groups=floorGroups(f);
       const slots=groups.reduce((sum,g)=>sum+g.slots.length,0);
       if(f.included)total+=slots;
       text=groups.length+' гр. · '+slots+' сл.';
     }catch(e){problem=true;text=e.message;}
     return {f,text,problem};
   });
   show('План этажей',()=>label(3,p.kind+' · Секция '+p.section+' · '+s.name)+
     '<div class="wfSummary"><div><b>Типовой этаж</b><p>Общих групп · '+p.typical.common.length+' &nbsp; Квартир · '+p.typical.units.length+'</p></div>'+
     ib('edit','Изменить типовой этаж',()=>edit(null,overview))+'</div>'+
     '<div class="flex spread">'+btn('edit','Параметры',settings,'link')+btn('plus','Исключение',()=>chooseFloor(floors),'link')+'</div>'+
     '<p>Нажмите на этаж, чтобы изменить квартиры, общие группы или слоты только для него. Исключения сохраняют собственную раскладку.</p>'+
     (p.from>1?'<div class="hint">'+(p.from===2?'Этаж 1 участвует':'Этажи 1–'+(p.from-1)+' участвуют')+' в нумерации. Таблицы создаются с этажа '+p.from+'.</div>':'')+
     '<div class="wfFloors">'+summaries.map(({f,text,problem})=>
       '<button class="wfFloor" type="button"'+tag(()=>edit(f.floor,overview))+'>'+
       '<span class="grow"><b>Этаж '+f.floor+'</b> '+(f.special?'<span class="pill pending">Исключение</span>':'')+
       '<span class="sub">'+(f.included?E(p.kind+' '+f.name):'Только расчёт')+'</span></span>'+
       '<span class="grow right"><b>'+E(flatLabel(f))+'</b><span class="sub'+(problem?' danger':'')+'">'+E(text)+'</span></span>'+ico('forward')+'</button>'
     ).join('')+'</div>'+
     footer('<p>Таблиц · '+included.length+' &nbsp; Исключений · '+exceptions.length+' &nbsp; Слотов · '+total+'</p>'+
       btn('tick','Создать таблицы',()=>{
         const list=generate(p,s.tables);
         change(()=>{s.tables.push(...list);pick(s,list[0]);},'home','Создано таблиц · '+list.length);
       },'btn primary')),undefined,()=>confirmAction('Выйти из мастера?','Несохранённый план будет закрыт.',closeSheet,'Выйти',overview));
 }
 function chooseFloor(floors){
   show('Этаж-исключение',()=>select('wfFloor','Этаж',floors.map(f=>opt(f.floor,'Этаж '+f.floor+' · '+flatLabel(f)+(f.special?' · настроен':''))).join(''))+
     '<p>Этаж остаётся в плане. За основу берётся его текущая раскладка.</p>'+
     btn('edit','Настроить этаж',()=>edit(+val('wfFloor'),overview),'btn primary')+btn('back','Вернуться к плану',overview,'btn link'),undefined,overview);
 }
 function edit(floor,back){
   const typical=floor===null;
   const info=typical?null:floorPlans(p,s.tables).find(f=>f.floor===floor);
   let l=copyLayout(typical?p.typical:info.layout);
   const caption=typical?'Типовой этаж':'Этаж '+floor+' · исключение';
   const base=typical?null:info.base;
   const names=()=>layoutNames(l,base,p.prefix);
   const slotsLine=(g,i)=>'<div class="wfSlots">'+
     inp('wfS'+i,'Слоты',g.slots,'placeholder="1–5, 9, 15" spellcheck="false"')+
     btn('table','Сетка',()=>pickSlots(i),'btn soft')+'</div>';
   function saveLayout(){
     const groups=validatedLayout(l,base,p.prefix);
     layoutItems(l).forEach((g,i)=>g.slots=slotText(groups[i].slots));
     l.common.forEach(g=>g.name=txt(g.name));
     if(typical){p.typical=copyLayout(l);configured=true;}
     else p.overrides[floor]=copyLayout(l);
     overview();
   }
   function draw(scroll=0){
     const items=layoutItems(l), captions=names();
     const again=()=>draw(sheet.scrollTop);
     const controls=()=>'<div class="wfFill">'+inp('wfPer','Слотов на квартиру',l.per,num)+
       btn('magic','Заполнить пустые',()=>{
         l.per=val('wfPer');fillEmptySlots(l);again();
       },'btn soft')+'</div>';
     show(caption,()=>label(2,'Группы и слоты · '+p.kind)+
       '<p>'+(typical?'Эта раскладка повторяется на каждом типовом этаже. Квартиры показаны по порядку на этаже.':
          'Здесь можно менять состав групп и номера слотов независимо от остальных этажей.')+'</p>'+
       (typical||floor>=1?select('wfCount','Квартир на этаже',Array.from({length:33},(_,i)=>opt(i,i,i===l.units.length)).join('')):'<p>На уровнях ниже 1-го этажа доступны только общие группы.</p>')+
       '<div class="wfTools">'+controls()+'<p>Общей группе назначается один свободный слот. Уже выбранные номера сохраняются.</p>'+
       btn('refresh','Очистить все слоты',()=>{
         const pos=sheet.scrollTop;
         confirmAction('Очистить все слоты?','Названия и число групп сохранятся. Номера можно выбрать заново.',()=>{
           layoutItems(l).forEach(g=>g.slots='');draw(pos);
         },'Очистить',()=>draw(pos));
       },'link')+'</div>'+
       '<p class="hint">Для каждой зоны выберите номера в сетке или введите их вручную, например 1–5, 9, 15. Слоты одного прибора не могут повторяться.</p>'+
       '<div class="flex spread"><h3>Общие группы · '+l.common.length+'</h3>'+btn('plus','Группа',()=>{
          requireThat(items.length<32,'На этаже уже 32 группы.');
          l.common.push({name:'',slots:''});again();
          $('wfN'+(l.common.length-1)).focus();
       },'link')+'</div>'+
       l.common.map((g,i)=>'<div class="wfZone"><div class="wfName">'+inp('wfN'+i,'Группа '+(i+1),g.name,'placeholder="Коридор" maxlength="80"')+
         ib('bin','Удалить группу '+(i+1),()=>{l.common.splice(i,1);again();})+'</div>'+slotsLine(g,i)+'</div>').join('')+
       (l.units.length?'<h3>Квартиры · '+l.units.length+'</h3>'+l.units.map((u,i)=>{
          const j=i+l.common.length;
          return '<div class="wfZone"><div class="flex spread"><b>'+E(captions[j])+'</b><span class="sub">Группа '+(j+1)+'</span></div>'+slotsLine(u,j)+'</div>';
       }).join(''):'')+
       (info?.special?btn('refresh','Вернуть типовой этаж',()=>{
         confirmAction('Вернуть типовую раскладку?','Изменения для этого этажа будут отменены.',()=>{
            delete p.overrides[floor];overview();
         },'Вернуть',again);
       },'btn danger'):'')+
       footer(btn('tick',typical?'К плану этажей':'Сохранить исключение',saveLayout,'btn primary')+
         btn('back','Назад',back,'btn link')),()=>{
          l.common.forEach((g,i)=>{$('wfN'+i).oninput=e=>g.name=e.target.value;});
          items.forEach((g,i)=>{$('wfS'+i).oninput=e=>g.slots=e.target.value;});
          $('wfPer').oninput=e=>l.per=e.target.value;
          if(typical||floor>=1)$('wfCount').onchange=e=>{
            const n=+e.target.value;
            const pos=sheet.scrollTop;
            function resize(){
              if(n<l.units.length)l.units.splice(n);
              while(l.units.length<n)l.units.push({slots:''});
              draw(pos);
            }
            if(n<l.units.length&&l.units.slice(n).some(g=>txt(g.slots))){
              confirmAction('Уменьшить число квартир?','Слоты последних квартир освободятся. Группы оставшихся квартир сохранят свои номера слотов.',resize,'Уменьшить',()=>draw(pos));
            }else resize();
          };
          sheet.scrollTop=scroll;
       },back);
   }
   function pickSlots(index){
     const pos=sheet.scrollTop, items=layoutItems(l),g=items[index],labels=names();
     const taken=new Map();
     items.forEach((other,i)=>{
       if(i===index)return;
       let nums;
       try{nums=slotNumbers(other.slots);}catch{throw Error('Сначала исправьте слоты группы «'+labels[i]+'».');}
       for(const n of nums)taken.set(n,labels[i]);
     });
     let initial;
     try{initial=slotNumbers(g.slots);}catch{initial=[];}
     const selected=new Set(initial.filter(n=>!taken.has(n)));
     const invalid=initial.length!==selected.size||(!initial.length&&txt(g.slots));
     const cancel=()=>draw(pos);
     function refresh(){
       $('wfTotal').textContent='Выбрано · '+selected.size;
       $('wfList').textContent=slotText(selected)||'Выберите номера в сетке';
       $('wfGrid').querySelectorAll('button[data-slot]').forEach(b=>b.setAttribute('aria-pressed',String(selected.has(+b.dataset.slot))));
     }
     function toggle(n){
       if(taken.has(n))return;
       if(selected.has(n))selected.delete(n);else selected.add(n);
       refresh();
     }
     show('Выбор слотов',()=>'<div class="flex spread"><b>'+E(labels[index])+'</b><span class="pill blue" id="wfTotal"></span></div>'+
       '<div id="wfList" class="wfList" aria-live="polite"></div>'+
       (invalid?'<p class="danger">Есть ошибочные или занятые номера. При сохранении останутся только выбранные в сетке.</p>':'')+
       '<div class="flex spread"><p>Серые заняты другой группой</p>'+btn('refresh','Снять все',()=>{selected.clear();refresh();},'link')+'</div>'+
       '<div id="wfGrid" class="wfGrid" role="group" aria-label="Слоты с 1 по 250">'+Array.from({length:250},(_,i)=>{
         const n=i+1,owner=taken.get(n);
         return '<button type="button" data-slot="'+n+'" aria-pressed="'+selected.has(n)+'" aria-label="Слот '+n+(owner?' · '+E(owner):'')+'"'+
          (owner?' disabled title="'+E(owner)+'"':tag(()=>toggle(n)))+'>'+n+'</button>';
       }).join('')+'</div>'+footer(btn('tick','Применить выбор',()=>{g.slots=slotText(selected);cancel();},'btn primary')+
           btn('back','Отмена',cancel,'btn link')),refresh,cancel);
   }
   draw();
 }
 settings();
}
