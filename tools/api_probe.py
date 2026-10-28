import base64
import json
import sys
import urllib.request

BASE = "http://127.0.0.1:4199"
AUTH = "Basic " + base64.b64encode(b"opencode:devpass123").decode()


def get(path):
    req = urllib.request.Request(BASE + path, headers={"Authorization": AUTH})
    with urllib.request.urlopen(req, timeout=10) as r:
        return json.loads(r.read().decode("utf-8"))


def main():
    spec = get("/openapi.json")
    paths = spec["paths"]
    mode = sys.argv[1] if len(sys.argv) > 1 else "list"
    if mode == "list":
        for p in sorted(paths):
            methods = ",".join(sorted(m.upper() for m in paths[p]))
            print(f"{methods:12} {p}")
    elif mode == "show":
        want = sys.argv[2]
        for p in sorted(paths):
            if want in p:
                print("==", p)
                print(json.dumps(paths[p], ensure_ascii=False, indent=1)[:3000])
    elif mode == "req":
        want = sys.argv[2]
        for p in sorted(paths):
            if want not in p:
                continue
            for method, op in paths[p].items():
                print("==", method.upper(), p)
                print(json.dumps(op.get("requestBody", {}), ensure_ascii=False)[:900])
                print("responses:", ",".join(op.get("responses", {})))
    elif mode == "schema":
        name = sys.argv[2]
        schemas = spec["components"]["schemas"]
        for key in sorted(schemas):
            if name in key:
                print("==", key)
                print(json.dumps(schemas[key], ensure_ascii=False, indent=1)[:2500])


main()
