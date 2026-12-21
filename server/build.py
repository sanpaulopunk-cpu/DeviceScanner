from pathlib import Path
base=Path(__file__).resolve().parent
(base/'App').mkdir(exist_ok=True)
src=base/'Interface'
html=(src/'frame.html').read_text(encoding='utf8')
html=html.replace('/*STYLE*/',(src/'style.css').read_text(encoding='utf8'))
js='\n'.join((src/(f+'.js')).read_text(encoding='utf8') for f in ['catalog','model','floors','files','icons','qr','niimbot','printer','rubetek','labels','wizard','server','uso','ui'])
assert '</script' not in js.lower()
(base/'App'/'DeviceScanner.html').write_text(html.replace('/*SCRIPT*/',js),encoding='utf8')
