"""DeviceScanner PNR pilot. Local SQLite history, explicit owner scoping and opaque sessions."""
import getpass
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import secrets
import sqlite3
import threading
import time
from contextlib import contextmanager

class Failure(Exception):
    def __init__(self, status, text):
        self.status, self.text = status, text
        super().__init__(text)

def check(ok, text="Проверьте формат запроса.", code=400):
    if not ok:
        raise Failure(code, text)

def login_name(raw):
    check(isinstance(raw, str) and re.fullmatch(r'[\w.@-]{2,60}',raw.strip()), "Логин от 2 до 60 символов без пробелов.")
    return raw.strip().casefold()

def digest(pwd, salt):
    check(isinstance(pwd, str) and 0 < len(pwd) <= 256, "Проверьте пароль.")
    return hashlib.scrypt(pwd.encode(), salt=salt, n=2**15, r=8, p=3, maxmem=64*1024*1024)

def text(value,limit=100,required=True):
    check(isinstance(value,str) and len(value)<=limit and (value.strip() or not required)
          and not re.search(r'[\x00-\x1f;]',value), "Проверьте название и данные таблицы.")
    return value.strip()

def validate_export(item):
    check(isinstance(item,dict) and item.get('app')=='DeviceScanner' and item.get('version')==2,'Нужна таблица DeviceScanner v2.')
    jk=text(item.get('jk'))
    t=item.get('table')
    check(isinstance(t,dict))
    out={'name':text(t.get('name')),'section':text(t.get('section',''),25,False),'floor':text(t.get('floor',''),12,False)}
    for optional in ('section','floor'):
        if optional not in t: out.pop(optional)
    if t.get('kind') in ('КС','ППК'):
        out['kind']=t['kind']
    csv=t.get('csv')
    check(isinstance(csv,str) and len(csv)<=160000 and '\x00' not in csv)
    out['csv']=csv
    groups=set()
    rows=set()
    nums=set()
    ready=pending=dupes=0
    state='start'
    for raw in csv.lstrip('\ufeff').splitlines():
        if not raw.strip(): continue
        fields=[c.strip() for c in raw.split(';')]
        if fields[0]=='#TABLE' and state=='start':
            check(len(fields)==3 and fields[1].startswith('Секция=') and fields[2].startswith('Этаж='))
            state='meta'
        elif fields==['#GROUPS'] and state in ('start','meta'):
            state='groups'
        elif fields==['#DEVICES'] and state in ('start','meta','groups'):
            state='head'
        elif state=='head':
            check(fields[:5]==['№','Тип','Серийный','HEX','№группы'] and fields[5:] in ([],['Блок']))
            state='rows'
        elif state in ('groups','rows'):
            check(re.fullmatch('[0-9]{1,3}',fields[0]) and 1<=int(fields[0])<=250)
            n=int(fields[0])
            if state=='groups':
                check(n not in groups and len(fields)==3 and fields[2] in ('Т','Д'))
                groups.add(n)
                continue
            check(n not in rows and len(fields) in (5,6))
            rows.add(n)
            value=fields[3]
            if value:
                check(re.fullmatch('(?:0[xX])?[a-fA-F0-9]{1,8}',value) and int(value,16)>0,'Ошибочный HEX в строке '+str(n))
                number=int(value,16)
                dupes+=int(number in nums)
                nums.add(number)
                ready+=1
            elif fields[1] or fields[2] or any(fields[5:]):
                pending+=1
        else:
            raise Failure(400,'Нужен формат CSV с группами и устройствами DeviceScanner.')
    check(state=='rows','Отсутствует раздел устройств.')
    safe={'app':'DeviceScanner','version':2,'jk':jk,'table':out}
    return safe,{'total':len(rows),'ready':ready,'pending':pending,'empty':len(rows)-ready-pending,'duplicates':dupes,'groups':len(groups)}

class PNR:
    def __init__(self,path):
        from management import migrate
        self.path=Path(path)
        self.lock=threading.RLock()
        self.sessions={}
        self.attempts={}
        self.random_salt=secrets.token_bytes(16)
        with self.connection() as db:
            db.executescript("""
            CREATE TABLE IF NOT EXISTS users(
              id INTEGER PRIMARY KEY, login TEXT UNIQUE NOT NULL, role TEXT NOT NULL,
              salt BLOB NOT NULL, credential BLOB NOT NULL, enabled INTEGER NOT NULL DEFAULT 1,
              profile TEXT UNIQUE NOT NULL);
            CREATE TABLE IF NOT EXISTS history(
              id INTEGER PRIMARY KEY, owner INTEGER NOT NULL REFERENCES users(id),
              source TEXT NOT NULL, site TEXT NOT NULL, name TEXT NOT NULL, revision INTEGER NOT NULL,
              saved INTEGER NOT NULL, summary TEXT NOT NULL, content TEXT NOT NULL,
              UNIQUE(owner,source,site,name,revision));
            CREATE INDEX IF NOT EXISTS ix_owner ON history(owner,source,site,name,id);
            """)
            migrate(self,db)
    @contextmanager
    def connection(self):
        with self.lock:
            db=sqlite3.connect(self.path, timeout=10)
            db.row_factory=sqlite3.Row
            try:
                db.execute('PRAGMA foreign_keys=ON')
                with db:
                    yield db
            finally:
                db.close()
    def create(self,db,name,password,role='employee'):
        username=login_name(name)
        check(isinstance(password,str) and 12<=len(password)<=256,'Нужен пароль от 12 до 256 символов.')
        salt=secrets.token_bytes(16)
        try:
            db.execute('INSERT INTO users(login,role,salt,credential,profile) VALUES(?,?,?,?,?)',
                       (username,role,salt,digest(password,salt),secrets.token_hex(16)))
        except sqlite3.IntegrityError:
            raise Failure(409,'Логин уже занят.')
    def initialize(self):
        with self.connection() as db:
            if db.execute("SELECT 1 FROM users WHERE role='admin'").fetchone(): return
            print('Первый запуск. Создайте пароль администратора admin, минимум 12 символов.')
            while True:
                pwd=getpass.getpass('Пароль: ')
                if pwd==getpass.getpass('Повторите пароль: ') and 12<=len(pwd)<=256:
                    self.create(db,'admin',pwd,'admin')
                    return
                print('Пароли не совпали или неверная длина.')
    def login(self,db,p,ip):
        username=login_name(p.get('login'))
        now=time.monotonic()
        for k in list(self.attempts):
            if self.attempts[k][1]<=now: del self.attempts[k]
        for k in list(self.sessions):
            if self.sessions[k][1]<=now: del self.sessions[k]
        for key,limit in [(ip,40),('user:'+username,8)]:
            check(self.attempts.get(key,(0,))[0]<limit,'Слишком много попыток. Подождите минуту.',429)
        u=db.execute('SELECT * FROM users WHERE login=?',(username,)).fetchone()
        value=digest(p.get('password'),u['salt'] if u else self.random_salt)
        if not u or not u['enabled'] or not hmac.compare_digest(value,u['credential']):
            for key in [ip,'user:'+username]:
                n,expiry=self.attempts.get(key,(0,now+60))
                self.attempts[key]=(n+1,expiry)
            raise Failure(401,'Неверный логин или пароль.')
        self.attempts.pop('user:'+username,None)
        token=secrets.token_urlsafe(32)
        self.sessions[token]=(u['id'],now+8*3600)
        from management import event
        event(db,username,'Вход в систему')
        return dict(token=token,login=username,role=u['role'],profile=u['profile'])
    def handle(self,op,p,token,ip):
        from management import deliver
        result=self._handle(op,p,token,ip)
        if op=='invite' and result['channel']=='smtp':return deliver(self,result)
        return result

    def _handle(self,op,p,token,ip):
        from management import ADMIN, accept, admin_call, available, clean_email, event, fields, users, write_revision
        check(isinstance(p,dict))
        with self.connection() as db:
            if op=='accept': return accept(self,db,p)
            if op=='login': return self.login(db,p,ip)
            session=self.sessions.get(token)
            check(session and session[1]>time.monotonic(),'Сеанс завершён. Войдите снова.',401)
            uid=session[0]
            user=db.execute('SELECT * FROM users WHERE id=? AND enabled=1',(uid,)).fetchone()
            check(user,'Доступ закрыт.',401)
            admin=user['role']=='admin'
            if op in ADMIN:
                check(admin,'Нужны права администратора.',403)
                return admin_call(self,db,op,p,user)
            if op=='hex': return {}
            if op=='logout':
                event(db,user['login'],'Выход из системы')
                self.sessions.pop(token,None)
                return {}
            if op in ('users','create','access'):
                check(admin,'Нужны права администратора.',403)
                if op=='create':
                    name=login_name(p.get('login'))
                    email=clean_email(p['email']) if p.get('email') else (name if '@' in name else '')
                    available(db,name)
                    available(db,email)
                    self.create(db,name,p.get('password'))
                    db.execute('UPDATE users SET fullname=?,phone=?,position=?,email=? WHERE login=?',(*fields(p),email,name))
                    event(db,user['login'],'Создание сотрудника',name)
                if op=='access':
                    target=p.get('id')
                    check(type(target) is int and type(p.get('enabled')) is bool)
                    check(db.execute("UPDATE users SET enabled=? WHERE id=? AND role='employee'",(int(p['enabled']),target)).rowcount==1)
                    account=db.execute('SELECT login FROM users WHERE id=?',(target,)).fetchone()
                    event(db,user['login'],'Доступ разрешён' if p['enabled'] else 'Доступ закрыт',account['login'])
                    self.sessions={k:v for k,v in self.sessions.items() if v[0]!=target}
                return {'users':users(db)}
            if op=='backup':
                source=p.get('source')
                check(isinstance(source,str) and re.fullmatch(r'[a-zA-Z0-9_-]{6,80}',source))
                return write_revision(db,uid,source,p.get('data'),user['login'])
            # Check ownership in SQL for both the list and single revision. Never accept a client owner.
            scope='1=1' if admin else 'h.owner=?'
            args=() if admin else (uid,)
            if op=='read':
                check(type(p.get('id')) is int)
                row=db.execute('SELECT h.content FROM history h WHERE h.id=? AND '+scope,(p['id'],*args)).fetchone()
                check(row,'Таблица не найдена.',404)
                return {'data':json.loads(row['content'])}
            if op=='list':
                start=p.get('offset',0)
                check(type(start) is int and 0<=start<10000000)
                latest='' if p.get('history') is True else ' AND NOT EXISTS (SELECT 1 FROM history n WHERE n.owner=h.owner AND n.source=h.source AND n.site=h.site AND n.name=h.name AND n.id>h.id)'
                sql='SELECT h.id,h.source,h.site,h.name,h.revision,h.saved,h.summary,u.login FROM history h JOIN users u ON u.id=h.owner WHERE '+scope+latest+' ORDER BY h.id DESC LIMIT 51 OFFSET ?'
                values=[dict(r) for r in db.execute(sql,(*args,start))]
                for r in values: r['summary']=json.loads(r['summary'])
                return {'tables':values[:50],'more':len(values)>50}
            raise Failure(404,'Неизвестный запрос.')

def production_store():
    root=Path(os.environ.get('LOCALAPPDATA',str(Path.home())))/'DeviceScanner-PNR'
    root.mkdir(parents=True,exist_ok=True)
    path=root/'pnr.sqlite3'
    print('База ПНР',path)
    return PNR(path)
