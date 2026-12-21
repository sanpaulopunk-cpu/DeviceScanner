'use strict';
// DeviceScanner Android NiimbotPrinter.kt. One page per confirmed user action.
const NIIM_SERVICE='e7810a71-73ae-499d-8c15-faa9aef0c3f2';
const NIIM_CHAR='bef8d6c9-9c21-4c9e-b632-bd58c1009f9f';
const delayMs=n=>new Promise(resolve=>setTimeout(resolve,n));
function niimFrame(cmd,bytes){
 let cs=cmd^bytes.length;
 for(const b of bytes)cs^=b;
 return Uint8Array.of(0x55,0x55,cmd,bytes.length,...bytes,cs,0xaa,0xaa);
}
function niimReader(accept){
 const buffer=[];
 return chunk=>{
   for(const byte of chunk)buffer.push(byte);
   while(buffer.length>=4){
     if(buffer[0]!==0x55||buffer[1]!==0x55){buffer.shift();continue;}
     const length=buffer[3],end=length+7;
     if(buffer.length<end)return;
     let cs=0;
     for(let j=2;j<end-3;j++)cs^=buffer[j];
     if(cs!==buffer[end-3]||buffer[end-2]!==0xaa||buffer[end-1]!==0xaa){buffer.shift();continue;}
     const packet=buffer.splice(0,end);
     if(packet[2]!==0xd3)accept(packet[2],packet.slice(4,end-3));
   }
 };
}
function niimRows(mono,w,h){
 requireThat(w>0&&w<=576&&h>0&&h<=576&&mono.length===w*h,'Проверьте размер носителя и ширину головки.');
 const frames=[],third=Math.floor(w/3);
 for(let y=0;y<h;){
   const coords=[],counts=[0,0,0],row=new Uint8Array(Math.ceil(w/8));
   for(let x=0;x<w;x++)if(mono[y*w+x]){
     counts[x<third?0:x<2*third?1:2]++;
     row[x>>3]|=128>>(x%8);
     coords.push(x>>8,x&255);
   }
   const idx=[y>>8,y&255];
   if(!coords.length){
     let n=1;
     while(n<255&&y+n<h&&!mono.subarray((y+n)*w,(y+n+1)*w).some(Boolean))n++;
     frames.push(niimFrame(0x84,[...idx,n]));y+=n;
   }else{
     const sparse=coords.length<=10;
     frames.push(niimFrame(sparse?0x83:0x85,[...idx,...counts,1,...(sparse?coords:row)]));y++;
   }
 }
 return frames;
}
function niimBitmap(canvas,size){
 const [mmW,mmH]=labelSizes[size],w=mmW*8,h=mmH*8;
 let src=canvas;
 if(canvas.width!==w||canvas.height!==h){
   src=document.createElement('canvas');src.width=w;src.height=h;
   src.getContext('2d').drawImage(canvas,0,0,w,h);
 }
 const rgba=src.getContext('2d').getImageData(0,0,w,h).data,mono=new Uint8Array(w*h);
 for(let k=0;k<mono.length;k++)mono[k]=rgba[k*4]<128?1:0;
 requireThat(mono.some(Boolean),'На этикетке нет изображения.');
 return {w,h,frames:niimRows(mono,w,h)};
}
const niimErrors={13:'Нет ленты.',16:'Проверьте тип бумаги.',17:'Проверьте установку бумаги.',19:'Плотность не поддерживается.',22:'Ошибка связи с принтером.',27:'Проверьте выход бумаги B3S.',34:'RFID не поддерживается.'};
function niimSession(send){
 let pending=null,failure=null;
 function fail(message){
   failure=Error(message);
   if(pending)pending.finish(null,failure);
 }
 const receive=niimReader((cmd,data)=>{
   if(cmd===0xdb){
     if(pending?.cmd===0x1a){pending.finish(null);return;}
     fail(niimErrors[data[0]]||'Принтер сообщил об ошибке '+data[0]+'.');return;
   }
   if(pending?.accept.includes(cmd))pending.finish(data);
   else if(cmd===0&&pending)pending.finish(null);
 });
 async function write(packet){
   if(failure)throw failure;
   await send(packet);
   if(failure)throw failure;
 }
 async function request(cmd,data,accept,optional=false,timeout=3000){
   if(failure)throw failure;
   let timer;
   const result=await new Promise((resolve,reject)=>{
     const finish=(value,err)=>{
       if(pending?.finish!==finish)return;
       clearTimeout(timer);pending=null;
       if(err)reject(err);else resolve(value);
     };
     pending={cmd,accept,finish};
     timer=setTimeout(()=>finish(null),timeout);
     write(niimFrame(cmd,data)).catch(e=>finish(null,e));
   });
   if(!result&&!optional)throw Error('Нет ответа принтера на команду 0x'+cmd.toString(16).toUpperCase()+'. Проверьте подключение и бумагу.');
   return result;
 }
 async function print(job,density,progress){
   const {w,h,frames}=job;
   requireThat(Number.isInteger(density)&&density>=1&&density<=5,'Плотность от 1 до 5.');
   await request(0x1a,[1],[0x1b],true,1500);
   await request(0xdc,[0,0,0,0],[0xd9,0xde],true,2000);
   await request(0x23,[1],[0x33]);
   await request(0x21,[density],[0x31]);
   await request(1,[0,1,0,0,0,0,0],[2]);
   await request(0xa3,[1],[0xb3],true,1500);
   await request(0x13,[h>>8,h&255,w>>8,w&255,0,1],[0x14]);
   for(let i=0;i<frames.length;i++){
     await write(frames[i]);
     if(!(i%12))progress('Передача · '+Math.round(100*i/frames.length)+'%');
   }
   await request(0xe3,[1],[0xe4]);
   progress('Ожидаем подтверждение печати…');
   const end=Date.now()+30000;
   while(Date.now()<end){
     const status=await request(0xa3,[1],[0xb3],true,1500);
     if(status?.length>=2&&(status[0]*256+status[1])>=1){
       await request(0xf3,[1],[0xf4]);
       return;
     }
     await delayMs(100);
   }
   throw Error('Принтер не подтвердил печать. Проверьте лист перед повтором.');
 }
 return {receive,print,fail};
}
