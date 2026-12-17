"""Assemble l'interface web d'Dandelya : insère les icônes Lucide et copie les polices.

Usage : python ui/build.py <dossier des icônes lucide> <dossier des polices Inter>
Le résultat va dans androidApp/src/main/assets/ui, publié aussi sur GitHub Pages.
"""
import json
import re
import shutil
import sys
from pathlib import Path

root = Path(__file__).resolve().parent.parent
icons_dir, fonts_dir = Path(sys.argv[1]), Path(sys.argv[2])
out = root / 'androidApp' / 'src' / 'main' / 'assets' / 'ui'
(out / 'fonts').mkdir(parents=True, exist_ok=True)

icons = {}
for f in icons_dir.glob('*.svg'):
    icons[f.stem] = re.sub(r'<!--.*?-->', '', f.read_text(encoding='utf-8'), flags=re.S).strip()

page = (root / 'ui' / 'app.template.html').read_text(encoding='utf-8')
page = re.sub(r'__ICON:([a-z0-9-]+)__', lambda m: f'<span class="i">{icons[m.group(1)]}</span>', page)
page = page.replace('__ICONS__', json.dumps(icons))
(out / 'index.html').write_text(page, encoding='utf-8')
for weight in ['Regular', 'Medium', 'SemiBold', 'Bold']:
    shutil.copy(fonts_dir / f'Inter-{weight}.ttf', out / 'fonts' / f'Inter-{weight}.ttf')
shutil.copy(root / 'ui' / 'logo.png', out / 'logo.png')
(out / 'version.json').write_text(
    json.dumps({'ui': (root / 'ui' / 'VERSION').read_text().strip()}), encoding='utf-8')
print('ok', len(icons), 'icônes')
