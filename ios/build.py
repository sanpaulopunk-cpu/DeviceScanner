from pathlib import Path
from base64 import b64encode
from sync_catalog import generate, MAIN
base=Path(__file__).resolve().parent
src=base/'Interface'
generate(src/'catalog.js')
logo=b64encode((MAIN/'res/drawable/prime_logo.webp').read_bytes()).decode('ascii')
html=(src/'frame.html').read_text(encoding='utf8')
html=html.replace('/*STYLE*/',(src/'style.css').read_text(encoding='utf8'))
js='\n'.join((src/(f+'.js')).read_text(encoding='utf8') for f in ['catalog','model','floors','files','icons','qr','niimbot','printer','rubetek','labels','wizard','server','uso','ui'])
js=js.replace('/*PRIME_LOGO*/',logo)
assert '</script' not in js.lower()
(base/'App'/'DeviceScanner.html').write_text(html.replace('/*SCRIPT*/',js),encoding='utf8')
