import assert from 'node:assert/strict';
const origin=new URL(process.argv[2]);
assert.equal(origin.hostname,'127.0.0.1');
const storage=new Map();
async function client(route,name) {
 const url=new URL(route,origin);
 const response=await fetch(url);
 assert.equal(response.status,200);
 const html=await response.text();
 assert.ok(html.includes('<title>PRIME ПНР · '+name+'</title>'));
 const source=html.split('<script>')[1].split('</script>')[0];
 const nodes=new Map();
 function el(id) {
   if(!nodes.has(id))nodes.set(id,{style:{},dataset:{},innerHTML:'',value:'',addEventListener(){},showModal(){this.open=true},close(){this.open=false}});
   return nodes.get(id);
 }
 const document={getElementById:el,documentElement:el('doc'),addEventListener(){}};
 const localStorage={getItem:k=>storage.get(k),setItem:(k,v)=>storage.set(k,v)};
 const window={location:url,scrollTo(){}};
 const code=source+'\nreturn {loginPNR,logoutPNR,serverCall,serverTables,backupPNR,db:()=>db,parseTable,site,table,pick,blank,persist,importRecords,handlers};';
 const app=new Function('window','document','localStorage','matchMedia','setTimeout','fetch',code)(
    window,document,localStorage,()=>({matches:false,addEventListener(){}}),()=>0,
    (path,options)=>fetch(new URL(path,url),options));
 assert.match(el('main').innerHTML,/Вход на сервер/);
 app.login=async (name)=>{
   el('pnrName').value=name;
   el('pnrPassword').value=process.env.TEST_ACCOUNT;
   await app.loginPNR();
 };
 app.list=async ()=>(await app.serverCall('list')).tables;
 app.el=el;
 return app;
}
const a=await client('/android','Android'),b=await client('/ios','iOS');
await a.login('admin');
for(const login of ['first@example.org','second@example.org'])
 await a.serverCall('create',{login,password:process.env.TEST_ACCOUNT});
await a.logoutPNR();
await a.login('first@example.org');
const site=a.site('Учебный дом'),table=a.table('1.3','1','3');
table.kind='ППК';
table.rows=Array.from({length:12},(_,i)=>a.blank(i+1));
site.tables.push(table);
a.db().sites.push(site);
a.pick(site,table);
await a.persist();
await a.backupPNR();
const [initial]=await a.list();
assert.equal(initial.summary.total,12);
assert.match(initial.source,/^androidweb_/);
await b.login('first@example.org');
assert.equal(b.db().sites.length,0);
const [saved]=await b.list();
assert.equal(initial.id,saved.id);
const data=(await b.serverCall('read',{id:saved.id})).data;
b.importRecords([data]);
assert.match(b.el('sheet').innerHTML,/Импорт таблиц/);
const button=[...b.el('sheet').innerHTML.matchAll(/data-go="(\d+)"/g)].at(-1)[1];
await b.handlers.get(button)();
await new Promise(r=>setImmediate(r));
assert.equal(b.db().sites[0].tables[0].rows.length,12);
assert.equal(b.db().sites[0].tables[0].name,table.name);
await b.backupPNR();
assert.deepEqual((await a.list()).map(t=>t.source.split('_')[0]).sort(),['androidweb','iosweb']);
await b.logoutPNR();
await b.login('second@example.org');
assert.deepEqual(await b.list(),[]);
await assert.rejects(b.serverCall('read',{id:saved.id}));
await b.logoutPNR();
await b.login('admin');
assert.equal((await b.list()).length,2);
console.log('Android to iOS and back, 12 slots, employee isolation and administrator visibility passed');
