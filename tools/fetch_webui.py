"""Скачивает бандлы веб-UI с dev-сервера в _work/webui/ и печатает их список."""
import base64
import os
import re
import urllib.request

BASE = "http://127.0.0.1:4199"
AUTH = "Basic " + base64.b64encode(b"opencode:devpass123").decode()
OUT = os.path.join("_work", "webui")


def fetch(path):
    req = urllib.request.Request(BASE + path, headers={"Authorization": AUTH})
    with urllib.request.urlopen(req, timeout=30) as r:
        return r.read()


os.makedirs(OUT, exist_ok=True)
html = fetch("/").decode("utf-8", "replace")
open(os.path.join(OUT, "index.html"), "w", encoding="utf-8").write(html)

refs = set(re.findall(r'(?:src|href)="([^"]+\.(?:js|mjs|css))"', html))
refs |= set(re.findall(r'"(/_assets/[^"]+\.js)"', html))
for ref in sorted(refs):
    if not ref.startswith("/"):
        continue
    name = ref.strip("/").replace("/", "_")
    blob = fetch(ref)
    open(os.path.join(OUT, name), "wb").write(blob)
    print(f"{len(blob):9}  {ref}")
print("refs found:", len(refs))
