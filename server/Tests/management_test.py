"""Temporary databases only. Real HTTP, mocked email, native Android wire format."""
from pathlib import Path
import tempfile,sqlite3,sys,json,threading,unittest,os,shutil
from unittest.mock import patch
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import pnr,management,desktop
from server import Ownership

class AdminTest(Ownership):
    def setUp(self):
        super().setUp()
        self.store=self.server.store
        self.admin=self.call('login',login='admin',password='testing-admin-123')['token']
        self.pwd='not-a-real-password'
    def test_credit(self):
        a=self.admin
        email='staff@example.org'
        invite=self.call('invite',a,email=email,fullname='Проверка',position='Инженер',phone='123',channel='link')
        code=invite['link'].split('#')[1]
        self.assertEqual(self.call('accept',code=code,preview=True)['email'],email)
        self.call('accept',code=code,password='short',expected=400)
        self.call('accept',code=code,password=self.pwd)
        self.call('accept',code=code,password=self.pwd,expected=410)
        self.call('invite',a,email=email,expected=409)
        employee=self.call('login',login=email,password=self.pwd)['token']
        for op in management.ADMIN:self.call(op,employee,expected=403)
        self.call('edituser',a,id=2,email=email,fullname='Анна',phone='789',position='ПНР')
        self.assertEqual(self.call('overview',a)['users'][1]['phone'],'789')
        self.assertNotIn(code,json.dumps(self.call('journal',a)))
        self.assertNotIn(code,json.dumps(self.call('invitations',a)))
        self.assertNotIn(code.encode(),Path(self.store.path).read_bytes())
        self.call('access',a,id=2,enabled=False)
        self.call('overview',employee,expected=401)
        self.call('login',login=email,password=self.pwd,expected=401)
    def test_links(self):
        a=self.admin
        mail='sample@example.com'
        old=self.call('invite',a,email=mail)
        new=self.call('invite',a,email=mail)
        self.call('accept',code=old['link'].split('#')[1],password=self.pwd,expected=410)
        self.call('revoke',a,id=new['id'])
        self.call('accept',code=new['link'].split('#')[1],password=self.pwd,expected=410)
        expired=self.call('invite',a,email=mail)
        with patch.object(management,'now',return_value=management.now()+200000):
            self.call('accept',code=expired['link'].split('#')[1],password=self.pwd,expected=410)
        self.call('invite',a,email=mail,channel='smtp',expected=400)
        self.store.origin='https://pnr.example.org:18743'
        self.store.mail=dict(host='smtp.example.org',port=587,tls='starttls',sender='sender@example.org',username='test',password='only-test')
        with patch('smtplib.SMTP') as transport:
            result=self.call('invite',a,email=mail,channel='smtp')
            self.assertNotIn('link',result)
            sender=transport.return_value.__enter__.return_value
            sender.starttls.assert_called_once()
            sender.login.assert_called_once()
            letter=sender.send_message.call_args.args[0]
            self.assertIn(self.store.origin+'/join#',letter.get_content())
            self.assertEqual(letter['To'],mail)
        with patch('smtplib.SMTP',side_effect=OSError):
            self.call('invite',a,email=mail,channel='smtp',expected=502)
            self.assertEqual(self.call('invitations',a)['invitations'][0]['state'],'failed')
    def test_android_and_restore(self):
        a=self.admin
        self.call('create',a,login='installer',password=self.pwd)
        u=self.call('login',login='installer',password=self.pwd)['token']
        data={'app':'DeviceScanner','version':2,'jk':'Дом','table':{'name':'1.4','section':'1','floor':'4'}}
        csv='#TABLE;Секция=1;Этаж=4\n#GROUPS\n1;Холл;Т\n#DEVICES\n№;Тип;Серийный;HEX;№группы;Блок\n1;ИПД;0000000000000001;00AB21;1;\n2;;;;0;'
        def send(s):
            data['table']['csv']=s
            return self.call('backup',u,source='android_aabbccdd-1111-2222-3333-123456abcdef',data=data)
        one=send(csv)
        self.call('mount',a,id=one['id'],slots=[2],before=[],expected=400)
        self.call('mount',a,id=one['id'],slots=[1],before=[])
        self.call('mount',a,id=one['id'],slots=[1],before=[],expected=409)
        self.call('draft',a,id=one['id'],slots=[1],kind='ППК')
        name=self.call('snapshot',a)['name']
        two=send(csv.replace('00AB21','AB22'))
        self.assertEqual(self.call('overview',a)['tables'][0]['installed'],0)
        self.call('mount',a,id=one['id'],slots=[1],before=[],expected=409)
        self.call('restore',a,name='../test.db',password='testing-admin-123',expected=404)
        self.call('restore',a,name=name,password='wrong-password',expected=403)
        self.assertEqual(self.call('restore',a,name=name,password='testing-admin-123')['changed'],1)
        self.assertEqual(len(self.call('snapshots',a)['copies']),2)
        latest=self.call('overview',a)['tables'][0]
        self.assertEqual((latest['revision'],latest['installed']),(3,1))
        self.assertEqual(self.call('read',u,id=latest['id'])['data']['table']['csv'],csv)
        self.call('revert',a,id=two['id'],current=two['id'],expected=409)
        four=self.call('revert',a,id=two['id'],current=latest['id'])
        self.assertEqual(four['revision'],4)
        self.assertEqual(len(self.call('versions',a,id=four['id'])['versions']),4)
        self.assertTrue(self.call('journal',a,query='ХЕКС')['rows']==[])
        self.assertTrue(self.call('journal',a,query='hex')['rows'])
        self.assertEqual(self.call('list',u)['tables'][0]['id'],four['id'])
    def test_migration(self):
        with tempfile.TemporaryDirectory() as d:
            old=Path(d)/'v04.db'
            with sqlite3.connect(old) as db:
                db.execute('CREATE TABLE users(id INTEGER PRIMARY KEY, login TEXT UNIQUE NOT NULL, role TEXT NOT NULL, salt BLOB NOT NULL,credential BLOB NOT NULL,enabled INTEGER NOT NULL DEFAULT 1,profile TEXT UNIQUE NOT NULL)')
                db.execute("INSERT INTO users VALUES (1,'worker@example.org','employee',?,?,?,?,?)".replace('?,?,?,?,?','?,?,?,?'),(b'old',b'old',1,'profile'))
            db.close()
            store=pnr.PNR(old)
            self.assertEqual(len(management.snapshots(old)),1)
            with store.connection() as con:
                self.assertEqual(management.users(con)[0]['email'],'worker@example.org')
            pnr.PNR(old)
            self.assertEqual(len(management.snapshots(old)),1)

if __name__=='__main__':unittest.main(defaultTest='AdminTest')
