"""Server-side administration for the local PNR service. No network connection on startup."""
from datetime import datetime, timezone
from email.message import EmailMessage
from email.utils import formatdate, make_msgid
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import secrets
import smtplib
import sqlite3
import ssl
import time
from pnr import Failure, check, digest, text, validate_export

LIMIT = 48*3600
LATEST = """SELECT h.*,u.login,u.fullname FROM history h JOIN users u ON h.owner=u.id
            JOIN (SELECT max(id) AS id FROM history GROUP BY owner,source,site,name) last ON last.id=h.id"""
def now():
    return int(time.time())

def clean_email(raw):
    value=text(raw,60).casefold()
    check(re.fullmatch(r'[a-z0-9_][a-z0-9_.-]*@[a-z0-9][a-z0-9.-]*\.[a-z]{2,}',value)
          and '..' not in value and '.@' not in value, 'Укажите электронную почту до 60 символов без пробелов и знака +.')
    return value

def fields(p):
    return tuple(text(p.get(key,''),limit,False) for key,limit in [('fullname',100),('phone',32),('position',80)])

def changes(item):
    rows={}
    on=False
    for line in item['table']['csv'].splitlines():
        p=[s.strip() for s in line.split(';')]
        if p[0]=='#DEVICES':
            on=True
        elif on and p[0].isdigit():
            rows[int(p[0])]=(p[1:]+[''])[:5]
    return rows

def delta(before,after):
    a=changes(before) if before else {}
    b=changes(after)
    changed=[i for i in sorted(set(a)|set(b)) if a.get(i)!=b.get(i)]
    labels=['тип','номер','HEX','группа','блок']
    altered=[name for k,name in enumerate(labels) if any(i in a and i in b and a[i][k]!=b[i][k] for i in changed)]
    info=[]
    if not before: info.append('первая копия')
    elif before['table']['csv'].split('#DEVICES')[0]!=after['table']['csv'].split('#DEVICES')[0]: info.append('группы или параметры')
    if altered: info.append(', '.join(altered))
    if changed: info.append('слоты '+', '.join(map(str,changed)))
    return ' · '.join(info) or 'метаданные таблицы'

def event(db,actor,action,target='',detail=''):
    db.execute('INSERT INTO audit(at,actor,action,target,detail) VALUES(?,?,?,?,?)',
               (now(),actor,action,target,detail))

def mail_send(settings,to,link):
    body=EmailMessage()
    body['From']=settings['sender']
    body['To']=to
    body['Subject']='DeviceScanner ПНР • приглашение сотрудника'
    body['Date']=formatdate(localtime=True)
    body['Message-ID']=make_msgid()
    body.set_content('Вас пригласили в DeviceScanner ПНР.\nПерейдите по ссылке и задайте пароль в течение 48 часов.\n\n'+
                     link+'\n\nВаш логин — '+to+'.\nЕсли вы не ожидали приглашения, не используйте ссылку.')
    ctx=ssl.create_default_context()
    host,port=settings['host'],settings['port']
    server=(smtplib.SMTP_SSL(host,port,timeout=10,context=ctx) if settings['tls']=='ssl'
            else smtplib.SMTP(host,port,timeout=10))
    with server as smtp:
        if settings['tls']=='starttls': smtp.starttls(context=ctx)
        smtp.login(settings['username'],settings['password'])
        smtp.send_message(body)

def marks(db,version):
    return [r[0] for r in db.execute('SELECT slot FROM mounted WHERE version=? ORDER BY slot',(version,))]

def write_revision(db,owner,source,item,actor,action='Копия таблицы',force_marks=None):
    safe,info=validate_export(item)
    content=json.dumps(safe,ensure_ascii=False,sort_keys=True,separators=(',',':'))
    key=(owner,source,safe['jk'],safe['table']['name'])
    prior=db.execute('SELECT id,revision,content FROM history WHERE owner=? AND source=? AND site=? AND name=? ORDER BY id DESC LIMIT 1',key).fetchone()
    if prior and prior['content']==content and (force_marks is None or force_marks==marks(db,prior['id'])):
        return {'id':prior['id'],'revision':prior['revision'],'changed':False}
    revision=1 if not prior else prior['revision']+1
    cur=db.execute('INSERT INTO history(owner,source,site,name,revision,saved,summary,content) VALUES(?,?,?,?,?,?,?,?)',
                   (*key,revision,now(),json.dumps(info),content))
    version=cur.lastrowid
    old=json.loads(prior['content']) if prior else None
    if force_marks is None:
        force_marks=[]
        if prior:
            earlier,new=changes(old),changes(safe)
            for i in marks(db,prior['id']):
                if i not in earlier or i not in new:continue
                _,sn,addr,*_=earlier[i]
                _,sn2,addr2,*_=new[i]
                if (sn and sn==sn2 and (not addr or not addr2 or int(addr,16)==int(addr2,16))) or (
                     not sn and not sn2 and addr and addr2 and int(addr,16)==int(addr2,16)):
                    force_marks.append(i)
    db.executemany('INSERT INTO mounted VALUES(?,?)',[(version,i) for i in force_marks])
    event(db,actor,action,' / '.join(key[2:]),'v'+str(revision)+' · '+source+' · '+delta(old,safe))
    return {'id':version,'revision':revision,'changed':True}

def same_key(r):
    return tuple(r[k] for k in ('owner','source','site','name'))

def backup_dir(path):
    return Path(path).parent/'Backups'

def snapshot(db,path):
    folder=backup_dir(path)
    folder.mkdir(exist_ok=True)
    name=datetime.now(timezone.utc).strftime('pnr-%Y%m%d-%H%M%S-')+secrets.token_hex(4)+'.sqlite3'
    tmp=folder/(name+'.part')
    try:
        # A distinct reading connection avoids blocking on uncommitted metadata.
        src=sqlite3.connect(path)
        out=sqlite3.connect(tmp)
        try:
            src.backup(out)
            check(out.execute('PRAGMA quick_check').fetchone()[0]=='ok','Не удалось проверить снимок.')
        finally:
            out.close()
            src.close()
        os.replace(tmp,folder/name)
    finally:
        if tmp.exists(): tmp.unlink()
    return name

def snapshots(path):
    result=[]
    for f in sorted(backup_dir(path).glob('pnr-*.sqlite3'),key=lambda f:f.stat().st_mtime,reverse=True):
        if not re.fullmatch(r'pnr-\d{8}-\d{6}-[a-f0-9]{8}\.sqlite3',f.name) or not f.is_file() or f.is_symlink():continue
        result.append(dict(name=f.name,size=f.stat().st_size,at=int(f.stat().st_mtime)))
    return result

def restore_data(db,path,name,actor):
    check(any(x['name']==name for x in snapshots(path)),'Снимок не найден.',404)
    src=sqlite3.connect((backup_dir(path)/name).resolve().as_uri()+'?mode=ro',uri=True)
    src.row_factory=sqlite3.Row
    try:
        src.execute('PRAGMA trusted_schema=OFF')
        check(src.execute('PRAGMA quick_check').fetchone()[0]=='ok','Снимок повреждён.')
        check(src.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='mounted'").fetchone(),
              'Снимок 0.4 предназначен для полного восстановления при выключенном сервере.')
        # Never roll back credentials or re-enable accounts through the web console.
        safety=snapshot(db,path)
        count=total=0
        for row in src.execute(LATEST):
            total+=1
            owner=db.execute("SELECT id FROM users WHERE login=? AND id=?",(row['login'],row['owner'])).fetchone()
            check(owner,'Владелец таблицы не совпадает. Восстановление отменено.')
            result=write_revision(db,row['owner'],row['source'],json.loads(row['content']),actor,
                                  'Восстановление из снимка',marks(src,row['id']))
            count+=int(result['changed'])
        event(db,actor,'Восстановление базы таблиц',name,'Изменено '+str(count)+' из '+str(total)+' · страховочная копия '+safety)
        return dict(changed=count,total=total,safety=safety)
    finally:src.close()

def migrate(store,db):
    cols={r[1] for r in db.execute('PRAGMA table_info(users)')}
    if 'fullname' not in cols and db.execute('SELECT 1 FROM users LIMIT 1').fetchone():
        snapshot(db,store.path)
    for col in ('fullname','email','phone','position'):
        if col not in cols:
            db.execute("ALTER TABLE users ADD COLUMN "+col+" TEXT NOT NULL DEFAULT ''")
    if 'email' not in cols:
        db.execute("UPDATE users SET email=login WHERE instr(login,'@')>0")
    db.executescript("""
        CREATE UNIQUE INDEX IF NOT EXISTS unique_email ON users(email) WHERE email<>'';
        CREATE TABLE IF NOT EXISTS invitations(
            id INTEGER PRIMARY KEY, email TEXT NOT NULL, fullname TEXT NOT NULL,phone TEXT NOT NULL,position TEXT NOT NULL,
            code BLOB NOT NULL UNIQUE, issued INTEGER NOT NULL, expires INTEGER NOT NULL, state TEXT NOT NULL, channel TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS audit(id INTEGER PRIMARY KEY, at INTEGER NOT NULL,
            actor TEXT NOT NULL, action TEXT NOT NULL, target TEXT NOT NULL, detail TEXT NOT NULL);
        CREATE TABLE IF NOT EXISTS kind_labels(owner INTEGER NOT NULL REFERENCES users(id),source TEXT NOT NULL,site TEXT NOT NULL,
            name TEXT NOT NULL,kind TEXT NOT NULL,PRIMARY KEY(owner,source,site,name));
        CREATE TABLE IF NOT EXISTS mounted(version INTEGER NOT NULL REFERENCES history(id),slot INTEGER NOT NULL,PRIMARY KEY(version,slot));
    """)
    store.origin='http://127.0.0.1:18743'
    store.mail=None

def users(db):
    return [dict(r) for r in db.execute('SELECT id,login,role,enabled,fullname,email,phone,position FROM users ORDER BY role,login')]

def available(db,email,other=-1):
    if not email:return
    check(not db.execute("SELECT 1 FROM users WHERE (login=? OR email=?) AND id<>?",(email,email,other)).fetchone(),
          'Эта почта уже используется.',409)

def accept(store,db,p):
    code=p.get('code','')
    check(isinstance(code,str) and re.fullmatch(r'[\w-]{43}',code),'Недействительная ссылка.')
    checksum=hashlib.sha256(code.encode()).digest()
    db.execute('BEGIN IMMEDIATE')
    inv=db.execute("SELECT * FROM invitations WHERE code=? AND state='pending' AND expires>?",(checksum,now())).fetchone()
    check(inv,'Срок ссылки истёк, она отозвана или уже использована.',410)
    if p.get('preview') is True:return {'email':inv['email'],'fullname':inv['fullname']}
    available(db,inv['email'])
    store.create(db,inv['email'],p.get('password'))
    db.execute('UPDATE users SET fullname=?,phone=?,position=?,email=? WHERE login=?',
               (inv['fullname'],inv['phone'],inv['position'],inv['email'],inv['email']))
    db.execute("UPDATE invitations SET state='accepted' WHERE id=?",(inv['id'],))
    event(db,inv['email'],'Регистрация по приглашению',inv['email'])
    return {'login':inv['email']}

def issue(store,db,p,actor):
    email=clean_email(p.get('email'))
    available(db,email)
    channel=p.get('channel','link')
    check(channel in ('link','smtp'))
    if channel=='smtp':
        check(store.mail and store.origin.startswith('https://'),'Для писем настройте HTTPS и SMTP. На этом компьютере можно создать ссылку.')
    code=secrets.token_urlsafe(32)
    link=store.origin+'/join#'+code
    key=hashlib.sha256(code.encode()).digest()
    db.execute("UPDATE invitations SET state='revoked' WHERE email=? AND state='pending'",(email,))
    cursor=db.execute("INSERT INTO invitations(email,fullname,phone,position,code,issued,expires,state,channel) VALUES(?,?,?,?,?,?,?,'pending',?)",
                      (email,*fields(p),key,now(),now()+LIMIT,channel))
    event(db,actor,'Создание приглашения',email,'SMTP' if channel=='smtp' else 'Ссылка')
    result={'id':cursor.lastrowid,'link':link,'email':email,'channel':channel}
    return result

def deliver(store,result):
    # SMTP network I/O must not hold the SQLite lock.
    try:
        mail_send(store.mail,result['email'],result['link'])
    except (OSError,smtplib.SMTPException,ValueError,RuntimeError,UnicodeError):
        with store.connection() as db:
            db.execute("UPDATE invitations SET state='failed' WHERE id=? AND state='pending'",(result['id'],))
            event(db,'SMTP','Ошибка отправки',result['email'])
        raise Failure(502,'Письмо не отправлено. Проверьте параметры SMTP. Эта ссылка недействительна.')
    with store.connection() as db:
        event(db,'SMTP','Сервер принял письмо',result['email'])
    return {'id':result['id'],'channel':'smtp'}

def overview(db):
    results=[]
    for r in db.execute(LATEST+' ORDER BY h.id DESC'):
        t=json.loads(r['content'])['table']
        info=json.loads(r['summary'])
        row={k:r[k] for k in ('id','site','name','owner','source','revision','saved','login','fullname')}
        row.update(section=t.get('section',''),floor=t.get('floor',''),kind=t.get('kind',''),**info)
        row['nativeKind']=row['kind']
        if not row['kind']:
            label=db.execute('SELECT kind FROM kind_labels WHERE owner=? AND source=? AND site=? AND name=?',same_key(r)).fetchone()
            if label: row['kind']=label[0]
        row['installed']=db.execute('SELECT count(*) FROM mounted WHERE version=?',(r['id'],)).fetchone()[0]
        results.append(row)
    return dict(tables=results,users=users(db))

def latest(db,row):
    return db.execute('SELECT max(id) FROM history WHERE owner=? AND source=? AND site=? AND name=?',same_key(row)).fetchone()[0]

ADMIN={'overview','employees','edituser','invite','invitations','revoke','journal','snapshots','snapshot','restore',
       'revert','detail','mount','draft','versions','kind'}
def admin_call(store,db,op,p,user):
    actor=user['login']
    n=p.get('id')
    if op=='overview':return overview(db)
    if op=='employees':return {'users':users(db)}
    if op=='edituser':
        check(type(n) is int)
        target=db.execute('SELECT login FROM users WHERE id=?',(n,)).fetchone()
        check(target,'Сотрудник не найден.',404)
        email=clean_email(p['email']) if p.get('email') else ''
        available(db,email,n)
        db.execute('UPDATE users SET fullname=?,phone=?,position=?,email=? WHERE id=?',(*fields(p),email,n))
        event(db,actor,'Изменение профиля',target['login'],'ФИО, телефон, должность и контактная почта')
        return {'ok':True}
    if op=='invite':return issue(store,db,p,actor)
    if op=='invitations':
        return dict(smtp=bool(store.mail and store.origin.startswith('https://')),origin=store.origin,
            invitations=[dict(r) for r in db.execute("""SELECT id,email,fullname,issued,expires,channel,
                CASE WHEN state='pending' AND expires<=? THEN 'expired' ELSE state END AS state
                FROM invitations ORDER BY id DESC""",(now(),))])
    if op=='revoke':
        check(type(n) is int)
        inv=db.execute("SELECT email FROM invitations WHERE id=? AND state='pending'",(n,)).fetchone()
        check(inv,'Приглашение уже недействительно.',409)
        db.execute("UPDATE invitations SET state='revoked' WHERE id=?",(n,))
        event(db,actor,'Отзыв приглашения',inv['email'])
        return {'ok':True}
    if op=='journal':
        before=p.get('before',2**62)
        check(type(before) is int and 0<before<=2**62)
        q=text(p.get('query',''),100,False).casefold()
        db.create_function('fold',1,lambda s:s.casefold())
        log=[dict(r) for r in db.execute("""SELECT * FROM audit WHERE id<? AND
          instr(fold(actor||' '||action||' '||target||' '||detail),?)>0 ORDER BY id DESC LIMIT 101""",(before,q))]
        return dict(rows=log[:100],more=len(log)>100)
    if op=='snapshots':return dict(copies=snapshots(store.path))
    if op=='snapshot':
        name=snapshot(db,store.path)
        event(db,actor,'Снимок базы',name)
        return dict(name=name)
    if op=='restore':
        check(hmac.compare_digest(digest(p.get('password'),user['salt']),user['credential']),'Неверный пароль администратора.',403)
        return restore_data(db,store.path,p.get('name'),actor)
    check(type(n) is int)
    row=db.execute('SELECT * FROM history WHERE id=?',(n,)).fetchone()
    check(row,'Нет такой таблицы.',404)
    data=json.loads(row['content'])
    if op=='detail':
        return dict(data=data,mounted=marks(db,n),id=n,revision=row['revision'],latest=latest(db,row))
    if op=='versions':
        revisions=db.execute('SELECT id,revision,saved,summary FROM history WHERE owner=? AND source=? AND site=? AND name=? ORDER BY id DESC',same_key(row))
        return dict(versions=[dict(r,summary=json.loads(r['summary'])) for r in revisions])
    if op=='revert':
        check(p.get('current')==latest(db,row),'Таблица обновилась. Проверьте версию и повторите.',409)
        return write_revision(db,row['owner'],row['source'],data,actor,'Возврат к v'+str(row['revision']),marks(db,n))
    check(n==latest(db,row),'Копия изменилась. Обновите список.',409)
    if op=='kind':
        check(p.get('kind') in ('ППК','КС','') and not data['table'].get('kind'),'Тип задан в исходной таблице.')
        db.execute('INSERT OR REPLACE INTO kind_labels VALUES(?,?,?,?,?)',(*same_key(row),p['kind']))
        event(db,actor,'Вид прибора',row['site']+' / '+row['name'],p['kind'] or 'Снята пометка')
        return {'ok':True}
    slots=p.get('slots')
    check(isinstance(slots,list) and len(slots)<=250 and all(type(i) is int for i in slots))
    check(len(set(slots))==len(slots))
    rows=changes(data)
    check(all(i in rows and (rows[i][1] or rows[i][2]) for i in slots),'Слот без привязки.')
    if op=='mount':
        before=marks(db,n)
        check(p.get('before')==before,'Отметки монтажа изменились. Откройте таблицу заново.',409)
        db.execute('DELETE FROM mounted WHERE version=?',(n,))
        db.executemany('INSERT INTO mounted VALUES(?,?)',[(n,i) for i in slots])
        detail='Добавлено '+str(sorted(set(slots)-set(before)))+' · снято '+str(sorted(set(before)-set(slots)))
        action='Проверка монтажа'
    elif op=='draft':
        check(slots and p.get('kind') in ('ППК','КС') and all(rows[i][2] for i in slots))
        detail=p['kind']+' · слоты '+str(sorted(slots))
        action='Подготовка проекта конфигурации'
    else: raise Failure(404,'Неизвестный запрос.')
    event(db,actor,action,row['site']+' / '+row['name'],'#'+str(n)+' · '+detail)
    return {'ok':True}
