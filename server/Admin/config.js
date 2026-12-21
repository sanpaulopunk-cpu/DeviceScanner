'use strict';
// A draft always originates from a local file, never from a server-side instrument image.
// Use actual device profiles, including any nested settings, rather than inventing reactions.
function parseTemplate(raw){
 const root=JSON.parse(raw.replace(/^\uFEFF/,''),(k,v)=>{
   requireThat(typeof v!=='number'||(Number.isFinite(v)&&(!Number.isInteger(v)||Number.isSafeInteger(v))),
    'В шаблоне есть число вне безопасного диапазона. Исходный файл сохранён.');
   return v;
 });
 const bundle=root?.$contentType==='json-bundle',names=bundle?Object.keys(root.$content?.$content||{}):[];
 requireThat(!bundle||names.length===1,'Нужен шаблон одного прибора.');
 const file=bundle?root.$content.$content[names[0]]:root;
 const content=file?.$content??file,rf=content?.rf,dev=rf?.dev,groups=rf?.groups;
 requireThat(Array.isArray(dev)&&dev.length===250&&Array.isArray(groups)&&groups.length===32,'Ожидается шаблон Rubetek на 250 слотов и 32 группы.');
 if(file.$compatible)requireThat(Array.isArray(file.$compatible)&&file.$compatible.includes('ppk-config-json'),'Неизвестный тип конфигурации.');
 const folder=file.$attachments?.$content?.usoConfig;
 const att=folder?.$content??{};
 requireThat((!file.$attachments||file.$attachments.$content)&&(!folder||folder.$content)&&typeof att==='object'&&!Array.isArray(att),'Неверный раздел вложений.');
 for(const d of dev)requireThat(d&&Number.isInteger(d.serial)&&d.serial>=0&&d.serial<=0xffffffff&&
     Number.isInteger(d.dev_type)&&d.dev_type>=0&&d.dev_type<=255&&Number.isInteger(d.group)&&
     d.group>=0&&d.group<=32&&typeof d.name==='string'&&Number.isInteger(d.reaction_mask),'Неверная запись УСО в шаблоне.');
 for(const [index,entry] of Object.entries(att)){
   requireThat(/^(0|[1-9]\d{0,2})$/.test(index)&&Number(index)<250&&entry&&typeof entry==='object','Некорректное вложение УСО.');
   const dt=entry.$compatible?.find(x=>typeof x==='string'&&x.startsWith('dev-type='));
   requireThat(!dt||dt==='dev-type='+dev[index].dev_type,'Несовпадение типа вложения слота '+(+index+1)+'.');
 }
 return {root,file,dev,att,groups,label:names[0]||content.ppk_name||'Шаблон',version:(file.$compatible||[]).join(' · ')};
}
function draftRows(t,base,profiles){
 const {devices,skipped}=usoPlan(t),eligible=[];
 for(const d of devices){
   const old=base.dev[d.n-1];
   if(d.derived||d.group>32){
     skipped.push({n:d.n,reason:d.derived?'Сначала сохраните HEX в таблице':'Группа вне диапазона 0–32'});continue;
   }
   // The high bit occurs in the supplied exported profiles. It is only a matching hint.
   // Only a profile actually selected by the operator supplies the written dev_type.
   const candidates=[];
   for(let i=0;i<profiles.dev.length;i++){
     const profile=profiles.dev[i];
     if(profile.dev_type===d.type||profile.dev_type===d.type+128)candidates.push(i);
   }
   if(!candidates.length){skipped.push({n:d.n,reason:'Нет образца для кода '+d.type});continue;}
   eligible.push({...d,old,candidates});
 }
 return {eligible,skipped:skipped.sort((a,b)=>a.n-b.n)};
}
function compileDraft(t,base,profiles,choices){
 const {eligible}=draftRows(t,base,profiles);
 requireThat(choices.length,'Выберите хотя бы один профиль.');
 const out=parseTemplate(JSON.stringify(base.root)),chosen=new Set(),diff=[];
 for(const {n,from} of choices){
   const item=eligible.find(r=>r.n===n);
   requireThat(item&&!chosen.has(n)&&item.candidates.includes(from),'Недопустимый профиль или повтор слота.');
   chosen.add(n);
   const target=n-1,old=base.dev[target],profile=profiles.dev[from];
   const attached=profiles.att[from];
   if(attached&&!out.file.$attachments?.$content?.usoConfig){
     requireThat(profiles.file.$attachments?.$content?.usoConfig?.$contentType==='folder','Неизвестный тип папки настроек.');
     out.file.$attachments??={$contentType:profiles.file.$attachments.$contentType,$content:{}};
     out.file.$attachments.$content.usoConfig={$contentType:'folder',$content:{}};
     out.att=out.file.$attachments.$content.usoConfig.$content;
   }
   if(attached)out.att[target]=JSON.parse(JSON.stringify(attached));
   else delete out.att[target];
   const next={...JSON.parse(JSON.stringify(profile)),serial:item.serial,group:item.group,name:item.name};
   out.dev[target]=next;
   diff.push({n,from:from+1,before:old.serial?usoHex(old.serial):'—',hex:item.hex,type:next.dev_type,name:item.name,
     group:item.group,mask:next.reaction_mask,disabled:!!next.disabled,oldAttachment:!!base.att[target],attachment:!!attached,
     oldType:old.dev_type,oldGroup:old.group,oldMask:old.reaction_mask});
 }
 for(const d of diff){
   const serial=out.dev[d.n-1].serial;
   const dup=out.dev.findIndex((v,i)=>i!==d.n-1&&v.serial===serial);
   requireThat(dup<0,'Повтор HEX в слотах '+d.n+' и '+(dup+1)+'. Проверьте незаменённые позиции шаблона.');
 }
 const output=JSON.stringify(out.root,null,2);
 parseTemplate(output);
 return {output,diff,retained:base.dev.filter((x,i)=>x.serial&&!chosen.has(i+1)).length};
}
