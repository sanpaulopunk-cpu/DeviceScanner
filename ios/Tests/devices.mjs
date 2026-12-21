// Offline checks. All identifiers are synthetic. No radio or external service is contacted.
import fs from 'node:fs';
import assert from 'node:assert/strict';
const code=['catalog','model','floors','files','qr','niimbot','printer','rubetek','labels']
 .map(f=>fs.readFileSync(new URL('../Interface/'+f+'.js',import.meta.url),'utf8')).join('\n');
const window={isSecureContext:true,navigator:{}};
const {blank,amrPlan,hexQueue,rubetekHex,updatedHexRows,niimReader,niimFrame,niimRows,niimSession,
       NIIM_SERVICE,NIIM_CHAR,printerState,searchPrinters,disconnectPrinter,sendNiimPacket,
       sheetPages,paintSheet,labelSettings}=new Function('window','sheet','bridge',code+'\nreturn {blank,amrPlan,hexQueue,rubetekHex,updatedHexRows,niimReader,niimFrame,niimRows,niimSession,NIIM_SERVICE,NIIM_CHAR,printerState,searchPrinters,disconnectPrinter,sendNiimPacket,sheetPages,paintSheet,labelSettings}')(window,{open:false},null);
const eq=assert.deepEqual;
const slots=Array.from({length:24},(_,i)=>blank(i+1,1));
eq(sheetPages(slots,slots.map(r=>r.n)).map(p=>p.length),[10,10,4]);
eq(sheetPages(slots,[11,7,1])[0].map(x=>x.n),[1,7,11]);
eq(labelSettings({size:'70×40'}).size,'70×40');
const places=[],mock={getContext(){return {save(){},restore(){},fillRect(){},translate(x,y){places.push([x,y]);},rotate(n){eq(n,Math.PI/2);},drawImage(src){eq([src.width,src.height],[160,112]);}};}};
paintSheet(mock,Array(10).fill({lines:[],qr:''}),()=>({getContext(){return {fillRect(){}};}}));
eq([mock.width,mock.height],[560,320]);
eq(places,[[112,0],[224,0],[336,0],[448,0],[560,0],[112,160],[224,160],[336,160],[448,160],[560,160]]);
assert.throws(()=>paintSheet(mock,Array(11)));
const mono=new Uint8Array(560*320);mono[0]=1;mono[559]=1;mono.fill(1,560,1120);
const frames=niimRows(mono,560,320);
eq(frames.map(a=>a[2]),[0x83,0x85,0x84,0x84]);
eq(frames[0].slice(4,14),Uint8Array.of(0,0,1,0,1,1,0,0,2,47));
eq(frames[1].slice(6,9),Uint8Array.of(186,186,188));
eq(frames[2][6],255);
const packets=[];
const reader=niimReader((op,d)=>packets.push([op,d]));
let broken=niimFrame(0x33,[1]);broken[4]^=1;
reader(Uint8Array.of(8,3,4,...broken,85));reader(niimFrame(0xb3,[0,1]).slice(1,4));
reader(Uint8Array.of(...niimFrame(0xb3,[0,1]).slice(4),...niimFrame(0xd3,[]),...niimFrame(0xe4,[1])));
eq(packets,[[0xb3,[0,1]],[0xe4,[1]]]);
const requests=[],responses={26:27,220:222,35:51,33:49,1:2,163:179,19:20,227:228,243:244};
const session=niimSession(async packet=>{
 const cmd=packet[2];requests.push(cmd);
 if(cmd===19)eq([...packet.slice(4,10)],[1,64,2,48,0,1]);
 if(responses[cmd])session.receive(niimFrame(responses[cmd],[0,1]));
});
await session.print({w:560,h:320,frames},3,()=>{});
eq(requests,[26,220,35,33,1,163,19,131,133,132,132,227,163,243]);
const error=niimSession(async packet=>{
 error.receive(packet[2]===26?niimFrame(27,[0]):niimFrame(219,[13]));
});
await assert.rejects(error.print({w:560,h:320,frames},3,()=>{}),/ленты/);
const sent=[];
let options;
window.navigator.bluetooth={requestDevice:async o=>{
 options=o;
 return {name:'B3S',addEventListener(){},gatt:{connected:true,disconnect(){this.connected=false;},
   async connect(){return {async getPrimaryService(svc){eq(svc,NIIM_SERVICE);return {async getCharacteristic(cid){
    eq(cid,NIIM_CHAR);return {properties:{notify:true,write:true},addEventListener(){},async startNotifications(){},
     async writeValueWithResponse(d){sent.push(d.length);}};
   }};}};}}};
}};
await searchPrinters();eq(options.optionalServices,[NIIM_SERVICE]);eq(printerState.mode,'ready');
await sendNiimPacket(frames[1]);eq(sent,[20,20,20,20,3]);
await disconnectPrinter();eq(printerState.mode,'idle');
eq(rubetekHex('<script>HEX: 999</script><b>HEX:</b>&nbsp;00AbCd'), '00ABCD');
eq(rubetekHex('hex : 0xABC123'), 'ABC123');
assert.throws(()=>rubetekHex('S/N 1234'));
assert.throws(()=>rubetekHex('HEX: AB01 HEX: AABB'));
assert.throws(()=>rubetekHex('HEX: 000000'));
const base='9900620000000999';
const block=amrPlan({rows:[]},base,'',1,[1,2,7],1);
const table={rows:[...block,{...blank(9),sn:'9902250000000092',type:'ИПД'},blank(14),{...blank(21),hex:'A1234'}]};
const q=hexQueue(table);
eq(q.count,5);eq(q.targets.length,2);eq(hexQueue(table,true).count,0);
const rows=updatedHexRows(table,q.targets[0],'A0020');
eq(rows.slice(0,4).map(r=>r.hex),['A0020','A001F','A001E','A0019']);
eq(table.rows[0].hex,'');eq(rows[5],blank(14));
assert.throws(()=>updatedHexRows(table,q.targets[1],'0A1234'));
assert.throws(()=>updatedHexRows(table,q.targets[0],'A1235'));
eq(hexQueue({rows}).count,1);
const linked={rows:[{...block[0],hex:'A1000'},...block.slice(1)]};
const known=hexQueue(linked).targets[0];eq(known.existing,'A1000');
eq(updatedHexRows(linked,known,known.existing)[1].hex,'A0FFF');
console.log('Sheet dimensions, BLE commands, Web Bluetooth mock, HEX parsing and offline AMR-4 passed.');
