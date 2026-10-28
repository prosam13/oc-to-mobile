"""Поддельный сервер обновлений для проверки Updater без релиза.

Запуск: python tools\\fake_update_server.py [--port 4400] [--version 9.9.9]
Отдаёт:
  GET /manifest.json         — манифест с одним файлом (обновляемый «сервер»)
  GET /files/opencode        — байты файла
Манифест соответствует формату, который ждёт AppUpdater:
  {"version": "...", "abi": "arm64-v8a",
   "files": [{"path": "server/opencode", "size": N, "sha256": "...", "url": "..."}]}
"""

import argparse
import hashlib
import json
import os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ARGS = None


def payload_bytes(version):
    """Детерминированное содержимое «нового бинарника» — чтобы sha256 был стабилен."""
    return (f"FAKE-OPENCODE {version}\n" + "x" * 4096 + "\n").encode()


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        try:
            print(f"[fake-update] {self.address_string()} {fmt % args}", flush=True)
        except Exception:
            pass

    def _send(self, code, body, ctype="application/json"):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path == "/manifest.json":
            data = payload_bytes(ARGS.version)
            sha = hashlib.sha256(data).hexdigest()
            if ARGS.bad_sha:
                # портим первый символ: проверка целостности должна отказать
                sha = ("0" if sha[0] != "0" else "1") + sha[1:]
            manifest = {
                "version": ARGS.version,
                "abi": "arm64-v8a",
                "files": [{
                    "path": "server/opencode",
                    "size": len(data),
                    "sha256": sha,
                    "url": f"http://{ARGS.host}:{ARGS.port}/files/opencode",
                }],
            }
            body = json.dumps(manifest, indent=2).encode()
            print(f"[fake-update] манифест version={ARGS.version} sha256={sha[:16]}{' (испорчен)' if ARGS.bad_sha else ''}",
                  flush=True)
            self._send(200, body)
            return
        if self.path == "/files/opencode":
            self._send(200, payload_bytes(ARGS.version), "application/octet-stream")
            return
        self._send(404, b"{}")


def main():
    global ARGS
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=4400)
    ap.add_argument("--host", default=os.environ.get("FAKE_UPDATE_HOST", "127.0.0.1"),
                    help="хост, который будет прописан в url манифеста (для эмулятора 10.0.2.2)")
    ap.add_argument("--version", default="9.9.9")
    ap.add_argument("--bad-sha", action="store_true", help="отдавать заведомо неверный sha256")
    ARGS = ap.parse_args()
    srv = ThreadingHTTPServer(("0.0.0.0", ARGS.port), Handler)
    srv.daemon_threads = True
    print(f"[fake-update] слушаю 0.0.0.0:{ARGS.port}, url в манифесте http://{ARGS.host}:{ARGS.port}",
          flush=True)
    srv.serve_forever()


main()
