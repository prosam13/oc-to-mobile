"""Читает SSE-поток /api/event и печатает события (для разведки формата).

python tools\\sse_probe.py [секунды] [лимит] [--url http://127.0.0.1:4199] [--password devpass123]
"""
import base64
import json
import sys
import time
import urllib.request

args = sys.argv[1:]
url = "http://127.0.0.1:4199"
password = "devpass123"
rest = []
i = 0
while i < len(args):
    if args[i] == "--url" and i + 1 < len(args):
        url = args[i + 1]
        i += 2
    elif args[i] == "--password" and i + 1 < len(args):
        password = args[i + 1]
        i += 2
    else:
        rest.append(args[i])
        i += 1

BASE = url.rstrip("/")
AUTH = "Basic " + base64.b64encode(f"opencode:{password}".encode()).decode()

seconds = float(rest[0]) if len(rest) > 0 else 5.0
limit = int(rest[1]) if len(rest) > 1 else 40

req = urllib.request.Request(BASE + "/api/event", headers={"Authorization": AUTH})
started = time.time()
count = 0
with urllib.request.urlopen(req, timeout=30) as r:
    print("status", r.status, r.headers.get("content-type"))
    for raw in r:
        if time.time() - started > seconds or count >= limit:
            break
        line = raw.decode("utf-8", "replace").rstrip()
        if not line:
            continue
        if line.startswith("data:"):
            payload = line[5:].strip()
            try:
                obj = json.loads(payload)
                if isinstance(obj, str):
                    obj = json.loads(obj)
                kind = obj.get("type") if isinstance(obj, dict) else type(obj).__name__
                print("EVENT", kind, json.dumps(obj, ensure_ascii=False)[:400])
            except Exception as exc:  # noqa: BLE001
                print("RAW", payload[:200], "parse:", exc)
        else:
            print("LINE", line[:200])
        count += 1
print("done, lines:", count)
