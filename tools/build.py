"""Builds index.html from src/template.html and the JSON files in data/.
Run from the repository root:  python tools/build.py
"""
import json, pathlib
root = pathlib.Path(__file__).resolve().parent.parent
esc = lambda o: json.dumps(o, ensure_ascii=False).replace('<', '\\u003c')
def load(name): return json.loads((root/'data'/name).read_text(encoding='utf-8'))
html = (root/'src/template.html').read_text(encoding='utf-8')
html = (html.replace('__DATA__', esc(load('notes.json')))
            .replace('__BUILTIN__', esc(load('questions.json')))
            .replace('__PLAN__', esc(load('plan.json'))))
# load Firebase settings before the app script
marker = '<script src="https://cdnjs.cloudflare.com/ajax/libs/xlsx/'
assert marker in html
html = html.replace(marker, '<script src="config.js"></script>\n' + marker, 1)
(root/'index.html').write_text(html, encoding='utf-8')
print('index.html written,', len(html)//1024, 'KB')
