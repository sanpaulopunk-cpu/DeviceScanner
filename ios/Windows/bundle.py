"""Build two HTML clients and adapt the pinned Windows server in a disposable copy."""
from pathlib import Path
import base64
import shutil
import sys

HERE = Path(__file__).resolve().parent
IOS = HERE.parent
LOGO = base64.b64encode((IOS.parent / 'app/src/main/res/drawable/prime_logo.webp').read_bytes()).decode('ascii')


def edit(src, before, after):
    if src.count(before) != 1:
        raise ValueError(f'Check upstream interface near {before!r}')
    return src.replace(before, after)


def patch(path, before, after):
    path.write_text(edit(path.read_text(encoding='utf-8'), before, after), encoding='utf-8')


def html(platform):
    name = 'Android' if platform == 'android' else 'iOS'
    src = (IOS / 'App/DeviceScanner.html').read_text(encoding='utf-8')
    src = edit(src, '<title>PRIME ПНР</title>', f'<title>PRIME ПНР · {name}</title>')
    src = edit(src, "const key='ds.ios.1';", f"const key='prime.pnr.{platform}.web.1';")
    src = edit(src, "(bridge?'ios_':'web_')+db.installation", f"'{platform}web_'+db.installation")
    src = edit(src, """'+ico('scan')+'DeviceScanner</div><h1>Сервер ПНР</h1>""",
        f'<img src="data:image/webp;base64,{LOGO}" alt="">PRIME ПНР · {name}</div><h1>Вход на сервер</h1>')
    src = edit(src, '<input type="file" id="importer"', '<input type="file" id="pnrZipFiles" multiple accept=".zip,application/zip" hidden>\n<input type="file" id="importer"')
    src = edit(src, 'if(hosted())loginScreen();else if(bridge)', (HERE/'transfer.js').read_text(encoding='utf-8')+'\nif(hosted())loginScreen();else if(bridge)')
    src = edit(src, "if(account)top+=btn('folder','Сервер ПНР · '+account.login,serverMenu,'btn soft')+gap;",
        """if(account)top+=btn('folder','Сервер ПНР · """ + name + """ · '+account.login,serverMenu,'btn soft')+
  '<p id="pnrState" role="status">'+E(account.note)+'</p>'+btn('upload','Перенести ЖК из ZIP',chooseTransfer,'btn soft')+gap;
 else top+='<a class="online" href="http://127.0.0.1:18743/""" + platform + """" target="_blank" rel="noopener noreferrer"><span>""" + name + """ · Локально</span>Войти на сервер ↗</a>'+offlineNotice();""")
    src = edit(src, "box(row('table',who.role==='admin'?", "btn('upload','Перенести ЖК из ZIP',chooseTransfer,'btn soft')+box(row('table',who.role==='admin'?")
    src = edit(src, "const node=$('pnrProgress');if(node)node.textContent=msg;", "for(const id of ['pnrProgress','pnrState']){const node=$(id);if(node)node.textContent=msg;}")
    src = edit(src, "let count=0;\n try{\n   const jobs=[];", """let count=0,active='';
 try{
   const sites=workSites();
   if(!sites.length){backupStatus(who,'В этом профиле браузера нет рабочих таблиц. Перенесите ЖК из ZIP или откройте серверные копии.');return;}
   const jobs=[];""")
    src = edit(src, "backupStatus(who,'Отправлено · '", "active=job.item.jk+' · '+job.item.table.name;\n     backupStatus(who,'Отправлено · '")
    src = edit(src, "backupStatus(who,'Копии актуальны · '+new Date()", "backupStatus(who,'Копии актуальны · С этого клиента — ЖК '+sites.length+' · таблиц '+sites.reduce((n,s)=>n+s.tables.length,0)+' · '+new Date()")
    src = edit(src, "backupStatus(who,e.message||String(e));","backupStatus(who,'Не отправлено · '+active+' — '+(e.message||String(e)));")
    src = edit(src, "x.source.split('_')[0]+' · v'", "({androidweb:'Android · HTML',iosweb:'iOS · HTML'}[x.source.split('_')[0]]||x.source.split('_')[0])+' · v'")
    src = src.replace('Start-Windows.cmd', 'PRIME-Server.exe').replace('Start-HEX.cmd', 'PRIME-Server.exe')
    src = src.replace("'<p>Запустите PRIME-Server.exe из комплекта сервера.", """'<p>Запустите PRIME-Server.exe и выберите нужную платформу в его окне.""")
    if platform == 'android':
        src = edit(src, "btn('upload','Открыть файл',chooseFile)", "btn('upload','Импорт ЖК из ZIP или JSON',chooseFile)")
        src = edit(src, "return top+gap+btn('magic','Мастер этажей',wizard)",
            """return top+gap+'<div class="android-actions">'+btn('upload','Импорт ЖК',chooseFile,'btn soft')+btn('plus','Новый объект',newSite,'btn soft')+'</div>'+gap+btn('magic','Мастер этажей',wizard)""")
        css = (HERE / 'android.css').read_text(encoding='utf-8')
    else:
        css = ''
    return edit(src, '</style><style id="pageLabelStyle">', """
.brand img{border-radius:8px}
.pnrTransfer{padding:14px;background:var(--card);border-radius:16px;margin-bottom:16px;display:grid;gap:8px}
#pnrState{padding:8px 0;text-align:center;overflow-wrap:anywhere}
#main>.online{margin-bottom:8px}
.online{display:flex;align-items:center;justify-content:space-between;padding:11px 14px;gap:8px;background:var(--blue);color:var(--accent);border-radius:12px;margin:0 0 16px;font-weight:650;font-size:14px;text-decoration:none}
.online span{color:var(--muted);font-weight:500}
@media print{.online{display:none}}
""" + css + '</style><style id="pageLabelStyle">')


def prepare(original, target):
    if target.exists():
        raise FileExistsError('Build directory must be new')
    shutil.copytree(original, target, ignore=shutil.ignore_patterns('*.sqlite*','*.json','*.pem','*.key','__pycache__','*.pyc','build','dist','App'))
    app = target / 'App'
    app.mkdir()
    for platform, name in [('android', 'Android'), ('ios', 'iOS')]:
        (app / f'PRIME-{name}.html').write_bytes(html(platform).encode('utf-8'))
    shutil.copyfile(app / 'PRIME-iOS.html', app / 'DeviceScanner.html')
    shutil.copyfile(HERE / 'START.html', app / 'START.html')
    shutil.copyfile(IOS / 'Interface/catalog.js', target / 'Interface/catalog.js')
    patch(target / 'desktop.py', "            if self.path in ('/admin','/admin/','/join'):", """            pages = {'/': 'START.html', '/ios': 'PRIME-iOS.html', '/android': 'PRIME-Android.html'}
            if self.path in pages:
                return self.reply(200,(ROOT/'App'/pages[self.path]).read_bytes(),'text/html; charset=utf-8')
            if self.path in ('/admin','/admin/','/join'):""")
    entry = target / 'prime_server.py'
    patch(entry, "self.button('Рабочие таблицы', lambda: self.open('/'))", """self.button('Android  ·  Рабочие таблицы', lambda: self.open('/android'))
        self.button('iOS  ·  Рабочие таблицы', lambda: self.open('/ios'))
        self.button('Инструкция', lambda: self.open('/'))""")
    patch(entry, "('/admin', '/admin.js', '/admin.css', '/join', '/')", "('/admin', '/admin.js', '/admin.css', '/join', '/', '/android', '/ios')")
    patch(target / 'Admin/index.html', 'DeviceScanner · Управление', 'PRIME · Управление')
    patch(target / 'Admin/panel.js', 'DeviceScanner<b>ПНР', 'PRIME<b>ПНР')
    patch(target / 'Admin/panel.js', "android:'Android',web:", "androidweb:'Android · HTML',iosweb:'iOS · HTML',android:'Android',web:")


if __name__ == '__main__':
    prepare(Path(sys.argv[1]), Path(sys.argv[2]))
