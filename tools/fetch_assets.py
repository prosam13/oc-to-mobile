#!/usr/bin/env python3
"""Скачивает веб-UI (index.html + /_assets/*) с любого открытого сервера opencode.

    python tools/fetch_assets.py --url http://127.0.0.1:5299 --out _work/webui_device
"""
import argparse
import os
import re
import sys
import urllib.request


def get(url, timeout=30):
    req = urllib.request.Request(url, headers={"User-Agent": "octomobile-fetch"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--url", default="http://127.0.0.1:5299")
    ap.add_argument("--out", default="_work/webui_device")
    a = ap.parse_args()
    base = a.url.rstrip("/")
    os.makedirs(a.out, exist_ok=True)

    idx = get(base + "/").decode("utf8", "replace")
    with open(os.path.join(a.out, "index.html"), "w", encoding="utf8") as f:
        f.write(idx)

    seen = set()
    queue = set(re.findall(r'(/_assets/[A-Za-z0-9_.\-/]+)', idx))
    ok, fail = 0, 0
    while queue:
        rel = queue.pop()
        if rel in seen:
            continue
        seen.add(rel)
        dest = os.path.join(a.out, rel.lstrip("/").replace("/", "_"))
        try:
            data = get(base + rel)
        except Exception as e:  # noqa: BLE001
            fail += 1
            print("fail", rel, e)
            continue
        with open(dest, "wb") as f:
            f.write(data)
        ok += 1
        if rel.endswith(".js"):
            text = data.decode("utf8", "replace")
            for nxt in re.findall(r'(/_assets/[A-Za-z0-9_.\-/]+\.(?:js|css))', text):
                if nxt not in seen:
                    queue.add(nxt)
    print("saved:", ok, "failed:", fail, "dir:", a.out)


if __name__ == "__main__":
    sys.exit(main())
