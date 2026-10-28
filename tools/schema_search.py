"""Ищет по схеме openapi.json: schema <substr> [needle] — имена схем и совпавшие фрагменты."""
import base64
import json
import sys
import urllib.request

BASE = "http://127.0.0.1:4199"
AUTH = "Basic " + base64.b64encode(b"opencode:devpass123").decode()

substr = sys.argv[1]
needle = sys.argv[2] if len(sys.argv) > 2 else None

req = urllib.request.Request(BASE + "/openapi.json", headers={"Authorization": AUTH})
spec = json.loads(urllib.request.urlopen(req, timeout=15).read().decode("utf-8"))
schemas = spec.get("components", {}).get("schemas", {})

for name in sorted(schemas):
    if substr not in name:
        continue
    blob = json.dumps(schemas[name], ensure_ascii=False)
    if needle and needle not in blob:
        continue
    print("==", name, "=>", blob[:600])
