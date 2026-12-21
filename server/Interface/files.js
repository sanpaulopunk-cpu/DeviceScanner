'use strict';
// ZIP store for writing, ZIP Deflate (Android) through WebKit Compression Streams for reading.
const enc = new TextEncoder(), dec = new TextDecoder('utf-8',{fatal:true});
function crc32(b) {
  let n=-1;
  for(let x of b){n^=x;for(let i=0;i<8;i++)n=(n>>>1)^((n&1)?0xedb88320:0);}
  return (~n)>>>0;
}
function concat(parts) {
  let out=new Uint8Array(parts.reduce((a,x)=>a+x.length,0)),at=0;
  for(let b of parts){out.set(b,at);at+=b.length;}return out;
}
function zipFiles(files) {
  const short=n=>[n&255,(n>>8)&255],int=n=>[...short(n),...short(n>>>16)];
  let offset=0,body=[],end=[];
  for(const [name,content] of files) {
    const fn=enc.encode(name), b=enc.encode(content);
    const meta=[20,0,0,8,0,0,0,0,33,0,...int(crc32(b)),...int(b.length),...int(b.length),...short(fn.length),0,0];
    let head=new Uint8Array([80,75,3,4,...meta,...fn]);
    body.push(head,b);
    end.push(new Uint8Array([80,75,1,2,20,0,...meta,...new Array(10).fill(0),...int(offset),...fn]));
    offset+=head.length+b.length;
  }
  const central=concat(end);
  return concat([...body,central,new Uint8Array([80,75,5,6,0,0,0,0,...short(files.length),...short(files.length),...int(central.length),...int(offset),0,0])]);
}
async function readZip(b) {
  const v=new DataView(b.buffer,b.byteOffset,b.byteLength), u=i=>v.getUint16(i,true),i32=i=>v.getUint32(i,true);
  let tail=b.length-22;
  while(tail>=0 && i32(tail)!==0x06054b50)tail--;
  requireThat(tail>=0 && u(tail+10)<=300,'Неподдерживаемый ZIP.');
  let p=i32(tail+16),names=[],sum=0;
  for(let i=0;i<u(tail+10);i++){
    requireThat(i32(p)===0x02014b50 && !(u(p+8)&1),'Нужен ZIP без пароля.');
    const method=u(p+10),crc=i32(p+16),size=i32(p+20),raw=i32(p+24),at=i32(p+42),name=dec.decode(b.slice(p+46,p+46+u(p+28)));
    p+=46+u(p+28)+u(p+30)+u(p+32);
    if(!name.toLowerCase().endsWith('.json')||name.startsWith('__MACOSX/'))continue;
    requireThat(raw<=2000000 && (sum+=raw)<=10000000 && i32(at)===0x04034b50,'Слишком большой или повреждённый ZIP.');
    const begin=at+30+u(at+26)+u(at+28);
    let out=b.slice(begin,begin+size);
    if(method===8){
      let stream;
      try{stream=new DecompressionStream('deflate-raw');}
      catch{throw Error('Эта версия системы не распаковывает ZIP. Распакуйте архив и выберите JSON.');}
      let reader=new Blob([out]).stream().pipeThrough(stream).getReader(),items=[],len=0;
      for(;;){
        let chunk=await reader.read();if(chunk.done)break;
        if((len+=chunk.value.length)>raw){await reader.cancel();throw Error('Некорректная длина файла ZIP.');}
        items.push(chunk.value);
      }
      out=concat(items);
    }else requireThat(method===0,'Неподдерживаемый метод сжатия ZIP.');
    requireThat(out.length===raw&&crc32(out)===crc,'Ошибка чтения ZIP.');
    names.push(JSON.parse(dec.decode(out)));
  }
  requireThat(names.length,'В ZIP нет файлов JSON.');return names;
}
const escapeHTML = s=>String(s??'').replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;').replace(/'/g,'&#39;');
const shortName = (r,t)=>(String(r.n)+r.type+(t.groups.find(g=>g.n===r.g)?.name||'')).replace(/[ -]/g,'');
function spreadsheet(t) {
  const rows=[['№','Название','Группа','HEX'],...t.rows.filter(r=>r.hex).map(r=>[r.n,Array.from(shortName(r,t)).slice(0,16).join(''),r.g,r.hex])];
  requireThat(rows.length>1,'Нет записей с HEX.');
  const xml='<?xml version="1.0" encoding="UTF-8" standalone="yes"?>';
  const ns='http://schemas.openxmlformats.org/',rel=ns+'officeDocument/2006/relationships',ss=ns+'spreadsheetml/2006/main';
  const relation=(type,path)=>xml+'<Relationships xmlns="'+ns+'package/2006/relationships"><Relationship Id="r1" Type="'+rel+'/'+type+'" Target="'+path+'"/></Relationships>';
  const data=rows.map((r,i)=>'<row r="'+(i+1)+'">'+r.map((x,j)=>'<c r="'+'ABCD'[j]+(i+1)+'" '+(typeof x==='number'?'t="n"><v>'+x+'</v>':'t="inlineStr"><is><t>'+escapeHTML(x)+'</t></is>')+'</c>').join('')+'</row>').join('');
  return zipFiles([
    ['[Content_Types].xml',xml+'<Types xmlns="'+ns+'package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>'],
    ['_rels/.rels',relation('officeDocument','xl/workbook.xml')],
    ['xl/workbook.xml',xml+'<workbook xmlns="'+ss+'" xmlns:r="'+rel+'"><sheets><sheet name="ПНР" sheetId="1" r:id="r1"/></sheets></workbook>'],
    ['xl/_rels/workbook.xml.rels',relation('worksheet','worksheets/sheet1.xml')],
    ['xl/worksheets/sheet1.xml',xml+'<worksheet xmlns="'+ss+'"><cols><col min="1" max="1" width="8" customWidth="1"/><col min="2" max="2" width="26" customWidth="1"/><col min="3" max="4" width="14" customWidth="1"/></cols><sheetData>'+data+'</sheetData></worksheet>']
  ]);
}
