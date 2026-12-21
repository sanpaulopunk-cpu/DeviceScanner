'use strict';
// A template carries group membership only. The serial numbers of actual devices never enter it.
function slotNumbers(input) {
 const raw=txt(input).replace(/[‐‑‒–—−]/g,'-').replace(/\s*-\s*/g,'-');
 if(!raw)return [];
 const used=new Set();
 for(const token of raw.split(/[,;\s]+/)){
   const m=/^([0-9]{1,3})(?:-([0-9]{1,3}))?$/.exec(token);
   requireThat(m,'Укажите номера или диапазоны слотов, например 1–5, 8, 12.');
   const lo=+m[1],hi=+(m[2]||m[1]);
   requireThat(lo>=1&&lo<=hi&&hi<=250,'Допустимы слоты 1–250 и диапазоны по возрастанию.');
   for(let i=lo;i<=hi;i++){
     requireThat(!used.has(i),'Слот '+i+' повторяется в одной группе.');
     used.add(i);
   }
 }
 return [...used].sort((a,b)=>a-b);
}
function slotText(numbers){
 const a=[...numbers].sort((x,y)=>x-y),tokens=[];
 for(let i=0;i<a.length;i++){
   const start=a[i];
   while(a[i+1]===a[i]+1)i++;
   tokens.push(start===a[i]?String(start):start+'–'+a[i]);
 }
 return tokens.join(', ');
}
function initialLayout(){
 return {common:[{name:'Коридор',slots:'1'},{name:'Холл',slots:'2'}],
   units:['3–4','5–6','7–8','9–10'].map(slots=>({slots})),per:2};
}
function layoutFromTable(t){
 const slots=g=>slotText(t.rows.filter(r=>r.g===g.n).map(r=>r.n));
 return {common:t.groups.filter(g=>!g.dynamic).map(g=>({name:g.name,slots:slots(g)})),
   units:t.groups.filter(g=>g.dynamic).map(g=>({slots:slots(g)})),per:2};
}
const layoutItems=l=>[...l.common,...l.units];
const copyLayout=l=>({common:l.common.map(g=>({...g})),units:l.units.map(g=>({...g})),per:l.per});
function layoutNames(l,base,prefix){
 return [...l.common.map((g,i)=>txt(g.name)||'Группа '+(i+1)),
    ...l.units.map((_,i)=>base===null?'Квартира '+(i+1):prefix+(base+i))];
}
function mapSlots(l,names,allowBlanks=false) {
 const owner=new Map();
 const slots=layoutItems(l).map((g,i)=>{
   let nums;
   try{nums=slotNumbers(g.slots);}catch(e){throw Error('«'+names[i]+'». '+e.message);}
   requireThat(allowBlanks||nums.length,'Выберите слоты для группы «'+names[i]+'».');
   for(const n of nums){
     requireThat(!owner.has(n),'Слот '+n+' выбран для двух групп «'+names[owner.get(n)]+'» и «'+names[i]+'».');
     owner.set(n,i);
   }
   return nums;
 });
 return {owner,slots};
}
function fillEmptySlots(l){
 const per=number(l.per,1,250,'Слотов на квартиру');
 const {owner,slots}=mapSlots(l,layoutNames(l,null,''),true);
 let next=1;
 const nextText=slots.map((assigned,i)=>{
   if(assigned.length)return slotText(assigned);
   const nums=[];
   for(let k=0;k<(i<l.common.length?1:per);k++){
     while(owner.has(next))next++;
     requireThat(next<=250,'Не хватает свободных слотов. Уменьшите число слотов на квартиру.');
     nums.push(next++);
   }
   return slotText(nums);
 });
 layoutItems(l).forEach((g,i)=>{g.slots=nextText[i];});
}
function validatedLayout(l,base,prefix){
 const names=layoutNames(l,base,prefix);
 requireThat(names.length>0&&names.length<=32,'Нужно от 1 до 32 групп вместе с квартирами.');
 l.common.forEach((g,i)=>requireThat(txt(g.name),'Укажите название группы № '+(i+1)+'.'));
 const {slots}=mapSlots(l,names);
 return names.map((name,i)=>({n:i+1,name:field(name),dynamic:i>=l.common.length,slots:slots[i]}));
}
function wizardParams(p,existing){
 const from=number(p.from,-10,250,'Первый этаж'),to=number(p.to,from,250,'Последний этаж');
 requireThat(to-from+1+existing.length<=250,'В одном объекте может быть до 250 таблиц.');
 return {section:field(p.section,25),kind:p.kind==='КС'?'КС':'ППК',from,to,first:number(p.first,1,99999,'Номер первой квартиры'),prefix:field(p.prefix,30,true)};
}
// Always count above-ground apartments from floor one, even for a partial export.
// For levels at or below zero, use common zones only. Their slots never advance the counter.
function floorPlans(p,existing){
 const {from,to,section,kind,first,prefix}=wizardParams(p,existing);
 const out=[],taken=[...existing];
 let flat=first;
 for(let floor=Math.min(1,from);floor<=to;floor++){
   const override=p.overrides[floor];
   const layout=override||(floor<1?{...p.typical,units:[]}:p.typical);
   const included=floor>=from;
   const base=flat, count=layout.units.length;
   if(floor>=1)flat+=count;
   const name=included?uniqueName(section+'.'+floor,taken):'';
   if(included)taken.push({name});
   out.push({floor,section,kind,prefix,included,base,count,layout,name,special:!!override});
 }
 return out;
}
function floorGroups(f){
 try{
   requireThat(f.floor>0||!f.count,'Квартиры нумеруются с 1-го этажа.');
   return validatedLayout(f.layout,f.base,f.prefix);
 }catch(e){throw Error('Этаж '+f.floor+'. '+e.message);}
}
function generate(p,existing=[]){
 return floorPlans(p,existing).filter(f=>f.included).map(f=>{
   const t=table(f.name,f.section,f.floor);
   t.kind=f.kind;
   for(const {slots,...group} of floorGroups(f)){
     t.groups.push(group);
     for(const n of slots)t.rows.push(blank(n,group.n));
   }
   t.rows.sort((a,b)=>a.n-b.n);
   return t;
 });
}
function suggestedSlot(t){
 return t.rows.find(r=>!bound(r))?.n ??
    Array.from({length:250},(_,i)=>i+1).find(n=>!t.rows.some(r=>r.n===n));
}
