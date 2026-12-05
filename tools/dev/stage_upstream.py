#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Распаковка upstream .deb без внешних зависимостей.

Читает ar-архив .deb, распаковывает data.tar.xz (lzma), достаёт через tarfile
два нужных файла:

    bin/opencode
    lib/opencode/libopencode-crhandler.so

и раскладывает их в stage0 (дерево Termux usr):

    <stage0>/extracted/data/data/com.termux/files/usr/{bin,lib/opencode}/...

Прежние файлы (если есть) сохраняются в <stage0>/bak-<timestamp>/ с той же
относительной структурой. В конце печатаются размеры и sha256.

Только стандартная библиотека Python.
"""

import argparse
import hashlib
import io
import lzma
import os
import shutil
import sys
import tarfile
import time
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parents[2]

# Относительные пути, которые нас интересуют (внутри Termux usr).
WANTED = [
    "bin/opencode",
    "lib/opencode/libopencode-crhandler.so",
]


def default_stage0() -> Path:
    candidates = [ROOT / "_work" / "stage0", ROOT.parent / "stage0"]
    for c in candidates:
        if c.exists():
            return c
    return candidates[0]


def read_ar(path: Path):
    """Возвращает словарь {имя: bytes} членов ar-архива."""
    data = path.read_bytes()
    if data[:8] != b"!<arch>\n":
        raise SystemExit("не ar-архив: %s" % data[:8])
    members = {}
    pos = 8
    while pos + 60 <= len(data):
        hdr = data[pos:pos + 60]
        name = hdr[0:16].decode("ascii", "replace").strip()
        size = int(hdr[48:58].decode("ascii").strip())
        body = data[pos + 60:pos + 60 + size]
        members[name.rstrip("/")] = body
        pos += 60 + size + (size & 1)
    return members


def decompress_member(members):
    """Достаёт распакованный data.tar из членов ar-архива."""
    for name in ("data.tar.xz", "data.tar.gz", "data.tar"):
        if name in members:
            raw = members[name]
            if name.endswith(".xz"):
                return lzma.decompress(raw)
            if name.endswith(".gz"):
                import gzip
                return gzip.decompress(raw)
            return raw
    raise SystemExit("в .deb нет data.tar.*: %s" % list(members))


def extract_wanted(raw: bytes):
    """Извлекает нужные файлы из tar-потока."""
    found = {k: None for k in WANTED}
    with tarfile.open(fileobj=io.BytesIO(raw)) as tf:
        for m in tf.getmembers():
            name = m.name.lstrip("./")
            for key in WANTED:
                if found[key] is None and name.endswith(key):
                    found[key] = tf.extractfile(m).read()
    return found


def backup_file(target: Path, usr: Path, bak: Path):
    if target.is_file():
        dest = bak / target.relative_to(usr)
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(target, dest)
        print("backup:", dest, dest.stat().st_size)
        return True
    return False


def main() -> int:
    ap = argparse.ArgumentParser(
        description="Распаковать upstream .deb и разложить bin/opencode и libopencode-crhandler.so в stage0.")
    ap.add_argument("deb", help="путь к .deb (opencode_<version>_aarch64.deb)")
    ap.add_argument("--stage0", default=None,
                    help="каталог stage0 (по умолчанию _work/stage0)")
    args = ap.parse_args()

    deb = Path(args.deb)
    if not deb.is_file():
        print("ОШИБКА: .deb не найден:", deb, file=sys.stderr)
        return 2

    stage0 = Path(args.stage0) if args.stage0 else default_stage0()
    usr = stage0 / "extracted" / "data" / "data" / "com.termux" / "files" / "usr"
    print("deb:", deb)
    print("stage0:", stage0)
    print("usr:", usr)

    members = read_ar(deb)
    print("ar members:", list(members.keys()))
    raw = decompress_member(members)
    found = extract_wanted(raw)
    for key in WANTED:
        if not found[key]:
            print("ОШИБКА: в .deb не найден %s" % key, file=sys.stderr)
            return 3

    timestamp = time.strftime("%Y%m%d-%H%M%S")
    bak = stage0 / ("bak-%s" % timestamp)
    print("backup dir:", bak)

    targets = {key: usr / key for key in WANTED}
    for key in WANTED:
        backup_file(targets[key], usr, bak)

    modes = {"bin/opencode": 0o755, "lib/opencode/libopencode-crhandler.so": 0o644}
    for key in WANTED:
        target = targets[key]
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(found[key])
        os.chmod(target, modes[key])
        digest = hashlib.sha256(found[key]).hexdigest()
        print("staged:", target, target.stat().st_size, "sha256", digest)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
