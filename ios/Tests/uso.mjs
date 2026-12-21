import fs from 'node:fs';
import assert from 'node:assert/strict';
const bundle=['catalog','model','floors','labels','uso'].map(f=>fs.readFileSync(new URL('../Interface/'+f+'.js',import.meta.url),'utf8')).join('\n');
function app(bridge=null,ws=undefined){
 return new Function('bridge','WebSocket',bundle+'\nreturn {usoPlan,usoSnapshot,usoTransfer,usoSimulator,usoBase,usoWrites,parseTable,amrPlan,blank,usoSocket,panelEvent,usoConflict};')(bridge,ws);
}
const {usoPlan,usoSnapshot,usoTransfer,usoSimulator,usoBase,usoWrites,parseTable,amrPlan,blank,usoConflict}=app();
const row={n:250,sn:'1002250000000000',type:'ИПД',hex:'0ABCDE',g:2,block:''};
const table={groups:[{n:2,name:'Квартира 2345'}],rows:[blank(2),row]};
const {devices,skipped}=usoPlan(table);
assert.equal(devices.length,1);
assert.deepEqual(skipped,[{n:2,reason:'Свободный слот'}]);
const first=devices[0],base=36435;
assert.equal(usoBase(250),base);
assert.equal(usoBase(1),33447);
assert.equal(first.name,'250ИПДКвартира '.slice(0,15));
assert.equal(first.cut,true);
assert.deepEqual(usoWrites(first),[
 ...Array.from({length:12},(_,i)=>[base+i,i<10?0:'']),
 [base,0xABCDE],[base+1,85],[base+3,2],[base+10,'250ИПДКв'],[base+11,'артира '],[base+4,397]]);
const fixtures=[{...row,n:1,hex:'ABCDE',sn:'1012250000000000'},row, {...row,n:3,hex:'a100',sn:''},
 {...row,n:4,sn:'2001070000000000',hex:'beef'}, {...row,n:5,hex:'oops',sn:'1992250000000000'}];
assert.equal(usoPlan({...table,rows:fixtures}).devices.length,0);
const amr=amrPlan({...table,rows:[]},'1000620000000000','1000',1,[1,2,9],2);
amr[3].hex='';
assert.deepEqual(usoPlan({...table,rows:amr}).devices.map(x=>[x.serial,x.type,x.mask]),[[4096,58,12],[4095,57,0],[4094,56,7168],[4087,55,24832]]);
const io=usoSimulator([{i:248,hex:'abc'},{i:249,hex:'def'}]);
const snapshot=await usoSnapshot(io);
assert.equal(snapshot[249],0xabc);
assert.ok(usoConflict({...first,serial:0xabc},snapshot));
await assert.rejects(usoTransfer(io,devices,snapshot,false),/занят/);
const trace=[];
const spy={ask:async q=>{trace.push(q);return io.ask(q);}};
assert.deepEqual(await usoTransfer(spy,devices,snapshot,true),[250]);
const writes=trace.filter(x=>'write'in x);
assert.deepEqual(writes,[{addr:222,write:0,value:286331153},...usoWrites(first).map(([write,value])=>({addr:222,write,value})),{addr:222,write:0,value:0}]);
const actual=await usoSnapshot(io);
assert.equal(actual[249],0xabc);assert.equal(actual[250],0xabcde);
await assert.rejects(usoTransfer(spy,devices,snapshot,true),/изменился состав/);
assert.equal(trace.filter(x=>'write' in x).length,writes.length);
for(const mode of ['nack','other','lost','missing','malformed','verify','unlocked']){
 const mock=usoSimulator(),log=[];
 const wire={async ask(req){
   log.push(req);
   if(mode==='missing'&&req.read===33447)return {read:req.read,result:true};
   if(mode==='malformed'&&req.read===33447)return {read:33448,result:true,value:0};
   if(req.write===base+2){
     if(mode==='nack')return {write:req.write,result:false};
     if(mode==='other')return {write:req.write+1,result:true};
     if(mode==='lost')throw Error('Разрыв');
   }
   if(mode==='unlocked'&&req.write===0&&!req.value)throw Error('Разрыв');
   const res=await mock.ask(req);
   if(mode==='verify'&&req.read===base+3)res.value=7;
   return res;
 }};
 await assert.rejects(usoTransfer(wire,devices,[null,...Array(250).fill(0)],false),
  mode==='verify'?/Расхождение/:mode==='unlocked'?/закрытие/:/запись|Запись/);
 if(['missing','malformed'].includes(mode))assert.ok(!log.some(q=>'write' in q));
 else{
   assert.deepEqual(log.filter(q=>'write' in q).at(-1),{addr:222,write:0,value:0});
   if(!['verify','unlocked'].includes(mode))assert.ok(!log.some(q=>q.write===base+3));
 }
}
// Swift bridge contract. No physical endpoint used.
let native,acked=false;
const fake=usoSimulator();
const bridge={async postMessage({op,id,data}){
 if(op==='usoOpen'||op==='usoClose')return true;
 assert.equal(op,'usoSend');
 const msg=JSON.parse(data);
 if(msg.ping===0){acked=true;return true;}
 if(!acked)native.panelEvent(id,'{"ping":1}','');
 const reply=await fake.ask(msg);
 native.panelEvent(id,JSON.stringify(reply),'');
 return true;
}};
native=app(bridge);
const link=native.usoSocket();
await link.open();
const slots=await native.usoSnapshot(link);
assert.ok(acked);
assert.deepEqual(await native.usoTransfer(link,devices,slots,false),[250]);link.close();
if(process.argv[2]==='--loopback'){
 const port=Number(process.argv[3]);
 class Loopback extends WebSocket{
   constructor(url){assert.equal(url,'ws://192.168.4.1:80/v2');super('ws://127.0.0.1:'+port+'/v2');}
 }
 const web=app(null,Loopback),wire=web.usoSocket();
 try{
   await wire.open();
   const before=await web.usoSnapshot(wire);
   assert.deepEqual(await web.usoTransfer(wire,devices,before,false),[250]);
 }finally{wire.close();}
}else if(process.argv[2]){
 const t=parseTable(JSON.parse(fs.readFileSync(process.argv[2],'utf8'))).t;
 const p=usoPlan(t),virtual=usoSimulator(),start=await usoSnapshot(virtual);
 assert.equal(p.devices.length,24);assert.equal(p.skipped.length,14);
 assert.equal((await usoTransfer(virtual,p.devices,start,false)).length,24);
 const end=await usoSnapshot(virtual);
 assert.ok(p.skipped.every(r=>end[r.n]===0));
 console.log('User fixture, 24 verified, 14 empty, commands including session',2+p.devices.reduce((s,d)=>s+usoWrites(d).length,0));
}
console.log('USO planning, exact reset, neighbours, acknowledgements, aborts, readback and bridge passed.');
