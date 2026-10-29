"""Докачивает все чанки UI, на которые ссылается index-*.js (имена с хешами)."""

import os
import re
import sys
import urllib.request

BASE = sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:5299"
OUT = sys.argv[2] if len(sys.argv) > 2 else "_work/webui_device"

src = os.path.join(OUT, "_assets_index-CT8TEw8Y.js")
text = open(src, "rb").read().decode("utf8", "replace")

names = set(re.findall(r"[A-Za-z0-9_\-]+-[A-Za-z0-9_\-]{8}\.js", text))
print("chunk names:", len(names))

ok = fail = 0
for name in sorted(names):
    rel = "/_assets/" + name
    dest = os.path.join(OUT, "_assets_" + name)
    if os.path.exists(dest):
        continue
    try:
        with urllib.request.urlopen(BASE + rel, timeout=20) as r:
            data = r.read()
        open(dest, "wb").write(data)
        ok += 1
    except Exception as e:  # noqa: BLE001
        fail += 1
        print("fail", name, e)
print("saved", ok, "failed", fail)
