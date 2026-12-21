"""Local DeviceScanner UI and same-origin reader for Rubetek. Python 3.9+, standard library only."""
import re
import json
import argparse
import ssl
from pnr import Failure, production_store
import webbrowser
import getpass
import os
from pathlib import Path
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import urllib.request
from urllib.error import URLError, HTTPError
from urllib.parse import urlsplit
import socket

ROOT = Path(__file__).resolve().parent
PORT = 18743
HOST = '127.0.0.1'
ADDRESS = f'{HOST}:{PORT}'
PAGE = '/DeviceScanner.html?reader=1'


class CardRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        dest=urlsplit(newurl)
        if dest.scheme!="https" or dest.netloc!="devices.rubetek.com" or dest.path.rstrip("/")!=urlsplit(req.full_url).path.rstrip("/"):
            return None
        return super().redirect_request(req,fp,code,msg,headers,newurl)


def rubetek(sn):
    if not re.fullmatch(r'[0-9]{16}', sn):
        raise ValueError('Expected a serial number')
    client = urllib.request.build_opener(CardRedirect)
    request = urllib.request.Request('https://devices.rubetek.com/sn/' + sn,
                                     headers={'Accept': 'text/html', 'User-Agent': 'DeviceScanner/0.4', 'Accept-Encoding': 'identity'})
    with client.open(request, timeout=12) as response:
        data = response.read(2_000_000)
        if len(data) == 2_000_000 or response.status != 200:
            raise ValueError('Invalid response from Rubetek')
        return data


class Reader(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):
        pass  # Do not log serial numbers.

    def reply(self, status, data=b'', content_type='text/plain; charset=utf-8'):
        self.send_response(status)
        self.send_header('Content-Type', content_type)
        self.send_header('Cache-Control', 'no-store')
        self.send_header('X-Content-Type-Options', 'nosniff')
        self.send_header('X-Frame-Options', 'DENY')
        self.send_header('Cross-Origin-Resource-Policy', 'same-origin')
        self.send_header('Content-Length', str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def valid_host(self):
        return self.headers.get('Host') == getattr(self.server,'address',ADDRESS)

    def card(self,sn):
        try:
            if not isinstance(sn,str) or not re.fullmatch('[0-9]{16}',sn):
                return self.reply(400)
            data=rubetek(sn)
        except HTTPError as error:
            return self.reply(error.code if error.code in (403,404,429) else 502)
        except (TimeoutError,socket.timeout):
            return self.reply(504)
        except URLError as error:
            return self.reply(504 if isinstance(error.reason,(TimeoutError,socket.timeout)) else 502)
        except (OSError,ValueError):
            return self.reply(502)
        return self.reply(200,data)

    def do_POST(self):
        if getattr(self.server,'standalone',False):
            return self.reply(403)
        if not self.valid_host() or self.headers.get('X-DeviceScanner')!='1':
            return self.reply(403)
        if self.headers.get('Sec-Fetch-Site','same-origin') != 'same-origin':
            return self.reply(403)
        if self.headers.get_content_type()!='application/json':
            return self.reply(415)
        m=re.fullmatch(r'/api/([a-z]+)',self.path)
        if not m:
            return self.reply(404)
        size=self.headers.get('Content-Length','')
        if not re.fullmatch(r'[0-9]{1,6}',size) or int(size)>600000:
            return self.reply(413)
        auth=self.headers.get('Authorization','')
        token=auth[7:] if auth.startswith('Bearer ') else ''
        try:
            payload=json.loads(self.rfile.read(int(size)).decode('utf-8'))
            result=self.server.store.handle(m[1],payload,token,self.client_address[0])
            if m[1]=="hex":
                return self.card(payload.get("sn"))
            code=200
        except Failure as e:
            code,result=e.status,{'error':e.text}
        except (ValueError,TypeError,RecursionError,UnicodeError):
            code,result=400,{'error':'Некорректный запрос.'}
        except Exception:
            code,result=500,{'error':'Ошибка локального хранилища. Проверьте место на диске.'}
        self.reply(code,json.dumps(result,ensure_ascii=True).encode(),'application/json')

    def do_GET(self):
        if not self.valid_host():
            return self.reply(403)
        if getattr(self.server,'standalone',False) and self.path=='/local':
            return self.reply(200,(ROOT/'App'/'DeviceScanner.html').read_bytes(),'text/html; charset=utf-8')
        if not getattr(self.server,'standalone',False):
            if self.path in ('/admin','/admin/','/join'):
                return self.reply(200,(ROOT/'Admin'/'index.html').read_bytes(),'text/html; charset=utf-8')
            if self.path=='/admin.css':
                return self.reply(200,(ROOT/'Admin'/'style.css').read_bytes(),'text/css; charset=utf-8')
            if self.path=='/admin.js':
                parts=[ROOT/'Interface'/(n+'.js') for n in ('catalog','model','floors','labels','uso')]
                parts.extend([ROOT/'Admin'/'config.js',ROOT/'Admin'/'panel.js'])
                return self.reply(200,b'\n'.join(f.read_bytes() for f in parts),'text/javascript; charset=utf-8')
        if self.path in (PAGE,'/','/DeviceScanner.html') and not getattr(self.server,'standalone',False):
            return self.reply(200, (ROOT/'App'/'DeviceScanner.html').read_bytes(), 'text/html; charset=utf-8')
        if self.client_address[0]!='127.0.0.1':
            return self.reply(403)
        item = re.fullmatch(r'/rubetek/([0-9]{16})', self.path)
        if not item:
            return self.reply(404)
        if self.headers.get('X-DeviceScanner') != '1' or self.headers.get('Sec-Fetch-Site','same-origin') != 'same-origin':
            return self.reply(403)
        return self.card(item[1])


if __name__ == '__main__':
    parser=argparse.ArgumentParser(description='DeviceScanner PNR')
    parser.add_argument('--standalone',action='store_true')
    parser.add_argument('--host',default=HOST)
    parser.add_argument('--name',help='DNS name from the trusted certificate')
    parser.add_argument('--cert')
    parser.add_argument('--key')
    parser.add_argument('--mail',help='Path to SMTP settings JSON')
    parser.add_argument('--admin',action='store_true')
    args=parser.parse_args()
    if args.standalone:
        with ThreadingHTTPServer((HOST,18744),Reader) as server:
            server.standalone=True
            server.address=HOST+':18744'
            url='http://'+server.address+'/local'
            print('DeviceScanner 0.5  '+url)
            webbrowser.open(url)
            try: server.serve_forever()
            except KeyboardInterrupt: pass
        raise SystemExit(0)
    local=args.host==HOST and not args.cert
    if not local and not (args.name and args.cert and args.key):
        parser.error('Use --host IP --name DNS --cert CERT --key KEY for HTTPS')
    address=ADDRESS if local else f'{args.name}:{PORT}'
    store=production_store()
    store.initialize()
    store.origin=('http://' if local else 'https://')+address
    if args.mail:
        if local: parser.error('Email links require an HTTPS address accessible to recipients.')
        from management import clean_email
        config=json.loads(Path(args.mail).read_text(encoding='utf-8-sig'))
        if (config.get('tls') not in ('starttls','ssl') or not isinstance(config.get('port'),int)
                or not 1<=config['port']<=65535 or not config.get('host') or not config.get('username')):
            parser.error('Check SMTP settings.')
        config['sender']=clean_email(config.get('sender'))
        config['password']=os.environ.get('PNR_SMTP_PASSWORD') or getpass.getpass('Пароль приложения SMTP (скрыт): ')
        if not config['password']:parser.error('SMTP password is empty.')
        store.mail=config
    with ThreadingHTTPServer((args.host,PORT),Reader) as server:
        server.address=address
        server.store=store
        if not local:
            context=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            context.load_cert_chain(args.cert,args.key)
            server.socket=context.wrap_socket(server.socket,server_side=True)
        url=store.origin+('/admin' if args.admin else PAGE)
        print('Admin  '+store.origin+'/admin')
        print('DeviceScanner PNR 0.5  '+url)
        print('Press Ctrl+C to stop.')
        webbrowser.open(url)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass
