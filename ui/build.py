"""Assemble l'interface web d'Ondelya : insère les icônes et numérote la version.

Usage : python3 ui/build.py          écrit androidApp/src/main/assets/ui, publié aussi sur GitHub Pages
        python3 ui/build.py --check  vérifie seulement que la page livrée correspond au modèle

On modifie ui/app.template.html, jamais index.html : le prochain assemblage l'effacerait.
Les icônes (Lucide, licence ISC) sont dans ui/icons.json. Les polices restent dans le dossier de sortie.
"""
import json
import re
import shutil
import sys
from pathlib import Path

root = Path(__file__).resolve().parent.parent
out = root / 'androidApp' / 'src' / 'main' / 'assets' / 'ui'

icons = json.loads((root / 'ui' / 'icons.json').read_text(encoding='utf-8'))
page = (root / 'ui' / 'app.template.html').read_text(encoding='utf-8')
page = re.sub(r'__ICON:([a-z0-9-]+)__', lambda m: f'<span class="i">{icons[m.group(1)]}</span>', page)
page = page.replace('__ICONS__', json.dumps(icons))
version = json.dumps({'ui': (root / 'ui' / 'VERSION').read_text(encoding='utf-8').strip()}, separators=(',', ':')) + '\n'

if '--check' in sys.argv:
    stale = [name for name, text in (('index.html', page), ('version.json', version)) if (out / name).read_text(encoding='utf-8') != text]
    if stale:
        sys.exit(f"{', '.join(stale)} : différent du modèle. Modifie ui/app.template.html puis lance python3 ui/build.py")
    print('La page correspond au modèle')
else:
    (out / 'index.html').write_text(page, encoding='utf-8')
    (out / 'version.json').write_text(version, encoding='utf-8')
    shutil.copy(root / 'ui' / 'logo.png', out / 'logo.png')
    print('ok', len(icons), 'icônes')
