#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Чтение и запись файлов README.md / NOTICES.md в репозиториях через gh api.

Подкоманды:

  get --repo <owner/repo> --path README.md [--out FILE]
      Скачивает содержимое файла (content из gh api, base64) и пишет байты в --out.
      Если --out не задан — пишет во временный каталог. Печатает sha.

  put --repo <owner/repo> --path NOTICES.md --file LOCAL.md --message "commit msg"
      Читает локальный файл, кодирует в base64, получает текущий sha через gh api
      и делает PUT contents. Печатает новый sha.

Только стандартная библиотека Python + gh CLI.
"""

import argparse
import base64
import json
import subprocess
import sys
import tempfile
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8", errors="replace")


def gh(args):
    """Запускает gh и возвращает stdout как строку; падает с понятной ошибкой."""
    proc = subprocess.run(["gh"] + args, capture_output=True)
    if proc.returncode != 0:
        err = proc.stderr.decode("utf-8", "replace").strip()
        raise SystemExit("gh %s\n%s" % (" ".join(args), err))
    return proc.stdout.decode("utf-8", "replace")


def gh_json(args):
    return json.loads(gh(args))


def cmd_get(args) -> int:
    repo = args.repo
    path = args.path
    info = gh_json(["api", "-H", "Accept: application/vnd.github+json",
                    "repos/%s/contents/%s" % (repo, path)])
    sha = info.get("sha")
    content = info.get("content", "")
    raw = base64.b64decode(content)
    out = Path(args.out) if args.out else Path(tempfile.gettempdir()) / Path(path).name
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_bytes(raw)
    print("repo:", repo)
    print("path:", path)
    print("sha:", sha)
    print("size:", len(raw))
    print("written:", out)
    return 0


def cmd_put(args) -> int:
    repo = args.repo
    path = args.path
    src = Path(args.file)
    if not src.is_file():
        print("ОШИБКА: локальный файл не найден:", src, file=sys.stderr)
        return 2

    sha = None
    try:
        existing = gh_json(["api", "repos/%s/contents/%s" % (repo, path)])
        sha = existing.get("sha")
    except SystemExit:
        sha = None  # файла ещё нет

    b64 = base64.b64encode(src.read_bytes()).decode("ascii")
    cmd = ["api", "-X", "PUT", "repos/%s/contents/%s" % (repo, path),
           "-f", "message=%s" % args.message,
           "-f", "content=%s" % b64]
    if sha:
        cmd += ["-f", "sha=%s" % sha]
    resp = gh_json(cmd)
    new_sha = (resp.get("content") or {}).get("sha")
    print("repo:", repo)
    print("path:", path)
    print("previous sha:", sha)
    print("new sha:", new_sha)
    print("commit:", (resp.get("commit") or {}).get("html_url"))
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description="Чтение/запись файлов репозитория через gh api.")
    sub = ap.add_subparsers(dest="command", required=True)

    g = sub.add_parser("get", help="скачать файл из репозитория")
    g.add_argument("--repo", required=True, help="owner/repo")
    g.add_argument("--path", required=True, help="путь внутри репозитория, напр. NOTICES.md")
    g.add_argument("--out", default=None, help="куда записать (по умолчанию Temp)")
    g.set_defaults(func=cmd_get)

    p = sub.add_parser("put", help="загрузить файл в репозиторий")
    p.add_argument("--repo", required=True, help="owner/repo")
    p.add_argument("--path", required=True, help="путь внутри репозитория, напр. README.md")
    p.add_argument("--file", required=True, help="локальный файл-источник")
    p.add_argument("--message", required=True, help="сообщение коммита")
    p.set_defaults(func=cmd_put)

    args = ap.parse_args()
    return args.func(args)


if __name__ == "__main__":
    raise SystemExit(main())
