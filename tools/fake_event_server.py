"""Поддельный opencode-сервер для проверки SSE и уведомлений без реального агента.

Запуск: python tools\\fake_event_server.py [--port 4300] [--password test123]
Эндпоинты: /api/info, /api/event (SSE), /api/session/{sid}/permission/{rid}/reply, / (HTML).
Через 3 секунды после подключения к /api/event присылает permission.asked,
после ответа — permission.replied.
"""

import argparse
import base64
import json
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ARGS = None
PASSWORD = "test123"
EVENT_LOCK = threading.Condition()
PENDING = []  # очередь событий (type, data)


def push(kind, data):
    with EVENT_LOCK:
        PENDING.append((kind, data))
        EVENT_LOCK.notify_all()


def auth_ok(header):
    if not header or not header.startswith("Basic "):
        return False
    try:
        raw = base64.b64decode(header[6:]).decode("utf-8")
    except Exception:
        return False
    return raw == f"opencode:{PASSWORD}"


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        print(f"[fake] {self.address_string()} {fmt % args}", flush=True)

    def _deny(self):
        self.send_response(401)
        self.send_header("WWW-Authenticate", 'Basic realm="Secure Area"')
        self.send_header("Content-Length", "0")
        self.end_headers()

    def do_GET(self):
        if self.path == "/":
            body = b"<!doctype html><title>Fake OpenCode</title><h1>fake opencode</h1>"
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if not auth_ok(self.headers.get("Authorization")):
            self._deny()
            return
        if self.path == "/api/info":
            body = json.dumps({"version": "fake-1.0", "pid": 0,
                               "urls": [f"http://127.0.0.1:{ARGS.port}"]}).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if self.path == "/api/event":
            self.stream_events()
            return
        self.send_response(404)
        self.send_header("Content-Length", "0")
        self.end_headers()

    def stream_events(self):
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Cache-Control", "no-cache")
        self.send_header("Connection", "close")
        self.end_headers()
        print("[fake] SSE подключён", flush=True)

        def send(obj):
            frame = f"data: {json.dumps(obj, ensure_ascii=False)}\n\n".encode()
            self.wfile.write(frame)
            self.wfile.flush()

        send({"id": "evt_" + uuid.uuid4().hex[:8], "type": "server.connected", "data": {}})
        time.sleep(3)
        await_id = "per_" + uuid.uuid4().hex[:8]
        send({"id": "evt_" + uuid.uuid4().hex[:8], "type": "permission.asked", "data": {
            "id": await_id,
            "sessionID": "ses_fake",
            "action": "bash",
            "resources": ["rm -rf build/"],
            "message": "Агент хочет выполнить rm -rf build/ в папке проекта",
        }})
        deadline = time.time() + 300
        try:
            while time.time() < deadline:
                with EVENT_LOCK:
                    if PENDING:
                        kind, data = PENDING.pop(0)
                    else:
                        kind, data = None, None
                if kind:
                    send({"id": "evt_" + uuid.uuid4().hex[:8], "type": kind, "data": data})
                    continue
                self.wfile.write(b": heartbeat\n\n")
                self.wfile.flush()
                time.sleep(2)
        except (BrokenPipeError, ConnectionResetError):
            print("[fake] SSE отключён клиентом", flush=True)

    def do_POST(self):
        if not auth_ok(self.headers.get("Authorization")):
            self._deny()
            return
        length = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(length) if length else b""
        parts = [p for p in self.path.split("/") if p]
        # /api/session/{sid}/permission/{rid}/reply
        if len(parts) == 6 and parts[0] == "api" and parts[3] == "permission" and parts[5] == "reply":
            sid, rid = parts[2], parts[4]
            print(f"[fake] РЕШЕНИЕ session={sid} request={rid} body={raw.decode('utf-8', 'replace')}",
                  flush=True)
            try:
                decision = json.loads(raw.decode("utf-8")).get("decision")
            except Exception:
                decision = "?"
            push("permission.replied", {"requestID": rid, "sessionID": sid, "decision": decision})
            self.send_response(204)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        self.send_response(404)
        self.send_header("Content-Length", "0")
        self.end_headers()


def main():
    global ARGS, PASSWORD
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=4300)
    ap.add_argument("--password", default="test123")
    ARGS = ap.parse_args()
    PASSWORD = ARGS.password
    srv = ThreadingHTTPServer(("0.0.0.0", ARGS.port), Handler)
    srv.daemon_threads = True
    print(f"[fake] слушаю 0.0.0.0:{ARGS.port} пароль={PASSWORD}", flush=True)
    srv.serve_forever()


main()
