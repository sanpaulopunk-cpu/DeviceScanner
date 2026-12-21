"""Bundle unmodified PNGs from simctl so the reviewer can scroll through them offline."""
from base64 import b64encode
from pathlib import Path
import os
import sys

web = '--webkit' in sys.argv
root = Path('web-preview' if web else 'preview')
screens = [
    ('home', 'Объекты', 'На карточке прибора видны готовые слоты и те, где ещё нет HEX.'),
    ('table', 'Таблица ППК', 'В учебной таблице 12 слотов. Можно отфильтровать строки без HEX и свободные места.'),
    ('wizard', 'Мастер этажей', 'Номер первой квартиры задаётся с первого этажа. Исключения меняют план отдельного этажа.'),
    ('slots', 'Выбор слотов', 'Для коридора выбраны слоты 1 и 11. Серые номера уже заняты другими группами.'),
    ('print', 'Печать и QR', 'Макет 70 × 40 мм с выбором слотов по HEX. В QR входят HEX и dev_type.'),
    ('dark', 'Тёмная тема', 'Главный экран с тёмным оформлением iOS.'),
]
run = str(int(os.environ['GITHUB_RUN_NUMBER']))
buttons = []
images = []
for i, (name, title, caption) in enumerate(screens, 1):
    raw = (root / f'{name}.png').read_bytes()
    if not raw.startswith(b'\x89PNG\r\n\x1a\n') or len(raw) < 20000:
        raise ValueError(f'Check simulator screenshot {name}')
    data = b64encode(raw).decode('ascii')
    buttons.append(f'<button aria-pressed="{str(i == 1).lower()}"><span>0{i}</span>{title}</button>')
    images.append(f'<figure{"" if i == 1 else " hidden"}><img src="data:image/png;base64,{data}" alt="{title}"><figcaption>{caption}</figcaption></figure>')

html = """<!doctype html>
<html lang="ru"><head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:; base-uri 'none'">
<title>PRIME ПНР · Симулятор iPhone</title>
<style>
*{box-sizing:border-box}body{margin:0;background:#f1f5fb;color:#142744;font:16px/1.45 system-ui,sans-serif}
main{width:min(980px,100%);margin:auto;min-height:100vh;display:grid;grid-template-columns:310px 1fr;gap:6vw;align-items:center;padding:24px}
aside{padding:10px 0}strong{font-size:14px;color:#2056ce;letter-spacing:1px}h1{font-size:clamp(26px,4vw,36px);line-height:1.12;letter-spacing:-1.3px;margin:12px 0}
p,figcaption{color:#485b76;font-size:15px}p{margin:0 0 24px}nav{display:grid;gap:6px}
button{color:inherit;text-align:left;background:transparent;border:0;border-radius:12px;font:inherit;font-weight:600;cursor:pointer;padding:13px 15px}
button span{font-size:13px;font-weight:500;opacity:.8;margin-right:18px;font-variant-numeric:tabular-nums}
button:hover{background:#e2ebfb}button[aria-pressed=true]{color:white;background:#1f56d5}
small{font-size:13px;color:#536681;display:block;margin:20px 10px 0}
figure{margin:0;text-align:center}img{cursor:zoom-in;display:block;margin:auto;max-height:82vh;max-width:100%;border-radius:34px;outline:5px solid #142033;box-shadow:0 14px 40px #13356426}
figcaption{margin:20px auto 0;max-width:405px}figure.full{position:fixed;inset:0;background:#121927;overflow:auto;z-index:2}
.full img{cursor:zoom-out;max-height:none;max-width:none;border-radius:0;outline:none}.full figcaption{display:none}
@media(max-width:710px){main{display:block;padding:15px}aside{padding:0}nav{display:flex;overflow:auto;margin:12px 0 18px}button{padding:10px 14px;white-space:nowrap}button span,small{display:none}h1{margin:4px 0}p{margin:6px 0;font-size:14px}img{max-height:68vh;border-radius:22px}}
</style></head>
<body><main><aside><strong>PRIME ПНР · №RUN_NO</strong><h1>Симулятор iPhone</h1>
<p>Шесть снимков из приложения с учебными данными.</p>
<nav aria-label="Экраны">BUTTONS</nav>
<small>Листайте стрелками ← →. Нажмите на снимок для просмотра в полном размере. Для возврата нажмите Esc.</small></aside>
<section aria-live="polite">IMAGES</section></main>
<script>
const buttons=[...document.querySelectorAll('button')], images=[...document.querySelectorAll('figure')];
let index=0;
function select(n){
 index=(n+images.length)%images.length;
 images.forEach((f,i)=>{f.classList.remove('full');f.hidden=i!==index;buttons[i].setAttribute('aria-pressed',String(i===index))});
 buttons[index].scrollIntoView({block:'nearest',inline:'nearest'});
}
buttons.forEach((b,i)=>b.onclick=()=>select(i));
images.forEach(f=>f.onclick=()=>f.classList.toggle('full'));
window.onkeydown=e=>{
 if(e.key==='Escape')images[index].classList.remove('full');
 if(e.key==='ArrowRight')select(index+1);
 if(e.key==='ArrowLeft')select(index-1);
};
</script></body></html>"""
if web:
    html = html.replace('Симулятор iPhone', 'WebKit · браузер').replace('Шесть снимков из приложения с учебными данными.', 'Браузерная проверка интерфейса на учебных данных. Размер окна 393 × 852.')
    html = html.replace('тёмным оформлением iOS', 'тёмным оформлением браузера')
(root / ('PRIME-WebKit.html' if web else 'PRIME-iPhone.html')).write_text(html.replace('RUN_NO', run).replace('BUTTONS', ''.join(buttons))
                                      .replace('IMAGES', ''.join(images)), encoding='utf-8')
