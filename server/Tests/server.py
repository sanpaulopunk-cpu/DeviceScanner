import http.client
import json
from pathlib import Path
import sys
import tempfile
import threading
import unittest

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import desktop
import pnr

class Ownership(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        server=desktop.ThreadingHTTPServer(('127.0.0.1',0),desktop.Reader)
        self.addCleanup(server.server_close)
        self.server=server
        server.address='127.0.0.1:'+str(server.server_port)
        server.store=pnr.PNR(Path(tmp.name)/'test.db')
        with server.store.connection() as db:
            server.store.create(db,'admin','testing-admin-123','admin')
        th=threading.Thread(target=server.serve_forever,daemon=True)
        th.start()
        self.addCleanup(server.shutdown)

    def call(self,op,token='',expected=200,**params):
        c=http.client.HTTPConnection(*self.server.server_address,timeout=10)
        c.request('POST','/api/'+op,json.dumps(params),{'Content-Type':'application/json',
                 'X-DeviceScanner':'1','Authorization':'Bearer '+token})
        r=c.getresponse()
        result=json.loads(r.read())
        c.close()
        self.assertEqual(r.status,expected,(op,result))
        return result

    def test_accounts(self):
        self.call('list',expected=401)
        self.call('login',login='admin',password='invalid',expected=401)
        admin=self.call('login',login='admin',password='testing-admin-123')['token']
        tokens=[]
        for name in ['Анна','Иван']:
            pwd='testing-employee-'+name
            self.call('create',admin,login=name,password=pwd)
            login=self.call('login',login=name,password=pwd)
            self.assertEqual(login['role'],'employee')
            tokens.append(login['token'])
        a,b=tokens
        self.call('create',a,login='guest',password='sample-user-usr',expected=403)
        self.call('users',a,expected=403)
        self.call('access',b,id=2,enabled=False,expected=403)
        self.call('backup',a,data={'wifi':{'password':'bad'}},source='web_test',expected=400)
        csv='#GROUPS\n1;Холл;Т\n#DEVICES\n№;Тип;Серийный;HEX;№группы;Блок\n1;ИПД;;AB21;1;\n2;ИПД;0000000000000002;;1;OFF-2\n3;;;;1;\n'
        data=dict(jk='Дом',app='DeviceScanner',version=2,table=dict(name='1.3',csv=csv))
        def send(token):
            return self.call('backup',token,source='web_test',data=data,owner=123)
        first=send(a)
        self.assertFalse(send(a)['changed'])
        second=send(b)
        self.assertNotEqual(first['id'],second['id'])
        self.call('read',b,expected=404,id=first['id'])
        self.assertEqual(self.call('read',admin,id=first['id'])['data'],data)
        self.assertEqual(self.call('read',a,id=first['id'])['data'],data)
        self.assertEqual(len(self.call('list',admin)['tables']),2)
        own=self.call('list',a,owner=3)['tables']
        self.assertEqual(len(own),1)
        self.assertEqual(own[0]['summary'],dict(total=3,ready=1,pending=1,empty=1,duplicates=0,groups=1))
        data['table']['csv']=csv.replace('AB21','1234')
        self.assertEqual(send(a)['revision'],2)
        self.assertEqual(len(self.call('list',a,history=True)['tables']),2)
        self.assertEqual(len(self.call('list',admin,history=True)['tables']),3)
        self.assertEqual(len(self.call('list',b,history=True)['tables']),1)
        self.call('access',admin,id=2,enabled=False)
        self.call('list',a,expected=401)
        self.call('logout',b)
        self.call('list',b,expected=401)
        self.call('list',admin)

if __name__=='__main__':
    unittest.main()
