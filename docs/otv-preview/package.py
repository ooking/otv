"""Bundle this offline UI preview without installing a web toolchain."""
import base64
import json
from pathlib import Path

source = Path(__file__).resolve().parent
output = source.parents[1] / 'dist' / 'OTV-YouTube.html'
output.parent.mkdir(exist_ok=True)


def read(name):
    return (source / name).read_text(encoding='utf-8')


def data(path):
    mime = 'jpeg' if path.suffix == '.jpg' else 'png'
    encoded = base64.b64encode(path.read_bytes()).decode('ascii')
    return f'data:image/{mime};base64,{encoded}'


html = read('index.html')
html = html.replace('<link rel="stylesheet" href="style.css">', f'<style>{read("style.css")}</style>')
html = html.replace('media/otv.png', data(source / 'media/otv.png'))
photos = {p.stem: data(p) for p in sorted((source / 'media').glob('*.jpg'))}
scripts = ['const photos = ' + json.dumps(photos) + ';']
for name in ('icons.js', 'library.js', 'app.js'):
    html = html.replace(f'<script defer src="{name}"></script>', '')
    code = read(name)
    for key in ('v.image', 'image'):
        code = code.replace('media/${' + key + '}.jpg', '${photos[' + key + ']}')
    scripts.append(code)
credits = read('photos.txt') + '\n' + read('media/LUCIDE-LICENSE')
scripts = '\n'.join(scripts)
html = html.replace('</body>', f'<!--\n{credits}\n-->\n<script>\n{scripts}\n</script></body>')
output.write_text(html, encoding='utf-8')
