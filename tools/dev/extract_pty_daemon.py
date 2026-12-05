#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Извлечение вшитого демона opencode-pty из бинаря server/opencode.

Демон opencode-pty (отдельный ELF aarch64) вшит в основной бинарь opencode
как bunfs-запись /$bunfs/root/opencode-pty-*. Рядом в метаданных bun лежат
sha256 (в hex) и версия. Этот скрипт:

  1. читает метаданные bunfs: путь записи, sha256, версию;
  2. сканирует бинарь на ELF-кандидатов (aarch64, разумный размер);
  3. для каждого кандидата перебирает длину base..base+8192 и сверяет sha256;
  4. печатает offset, вычисленный размер (base), реальную длину, sha256 и версию;
  5. (если не задан --scan-only) сохраняет найденный демон в файл --out.

Только стандартная библиотека Python.
"""

import argparse
import hashlib
import re
import struct
import sys
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

# Корень проекта = _work/main (tools/dev/<этот файл>)
ROOT = Path(__file__).resolve().parents[2]
MAX_EXTRA = 8192
ELF_MACHINE_AARCH64 = 0xB7
MIN_SIZE = 1_000_000
MAX_SIZE = 8_000_000


def default_stage0() -> Path:
    """Возвращает каталог stage0 по умолчанию (относительно корня проекта)."""
    candidates = [ROOT / "_work" / "stage0", ROOT.parent / "stage0"]
    for c in candidates:
        if c.exists():
            return c
    return candidates[0]


def elf_size(data: bytes, off: int):
    """Размер ELF-образа по сегментам/секциям или None, если это не ELF64 LE."""
    if data[off:off + 4] != b"\x7fELF" or data[off + 4] != 2 or data[off + 5] != 1:
        return None
    e_type = struct.unpack_from("<H", data, off + 16)[0]
    e_machine = struct.unpack_from("<H", data, off + 18)[0]
    e_phoff = struct.unpack_from("<Q", data, off + 32)[0]
    e_shoff = struct.unpack_from("<Q", data, off + 40)[0]
    e_phentsize = struct.unpack_from("<H", data, off + 54)[0]
    e_phnum = struct.unpack_from("<H", data, off + 56)[0]
    e_shentsize = struct.unpack_from("<H", data, off + 58)[0]
    e_shnum = struct.unpack_from("<H", data, off + 60)[0]
    end = 0
    for i in range(e_phnum):
        base = off + e_phoff + i * e_phentsize
        if base + 40 > len(data):
            return None
        p_off = struct.unpack_from("<Q", data, base + 8)[0]
        p_filesz = struct.unpack_from("<Q", data, base + 32)[0]
        end = max(end, p_off + p_filesz)
    if e_shoff and e_shnum:
        base = off + e_shoff + (e_shnum - 1) * e_shentsize
        if base + 40 <= len(data):
            sh_off = struct.unpack_from("<Q", data, base + 24)[0]
            sh_size = struct.unpack_from("<Q", data, base + 32)[0]
            end = max(end, sh_off + sh_size)
    return {"off": off, "size": end, "machine": e_machine, "type": e_type}


def find_metadata(data: bytes):
    """Находит запись bunfs opencode-pty и её sha256/версию из метаданных."""
    pat_path = re.compile(rb"/\$bunfs/root/opencode-pty-[^\x00]*")
    pat_sha = re.compile(rb"\x09\x00\x00\x00\x40\x00\x00\x00([0-9a-f]{64})")
    pat_ver = re.compile(rb"\x09\x00\x00\x00\x05\x00\x00\x00(\d+\.\d+\.\d+)")
    for m in pat_path.finditer(data):
        s = m.start()
        # Перед строкой идёт тег 9 (string) и 4-байтная длина (little-endian).
        if data[s - 8:s - 4] != b"\x09\x00\x00\x00":
            continue
        length = struct.unpack_from("<I", data, s - 4)[0]
        if length != len(m.group()):
            continue
        tail = data[s:s + 400]
        ms = pat_sha.search(tail)
        if not ms:
            continue
        mv = pat_ver.search(tail)
        return {
            "meta_off": s,
            "path": m.group().decode("utf-8", "replace"),
            "sha256": ms.group(1).decode("ascii"),
            "version": mv.group(1).decode("ascii") if mv else None,
        }
    return None


def scan_elf_candidates(data: bytes):
    """Список ELF-кандидатов aarch64 подходящего размера."""
    res = []
    start = 0
    while True:
        i = data.find(b"\x7fELF", start)
        if i < 0:
            break
        start = i + 1
        info = elf_size(data, i)
        if not info:
            continue
        if (info["machine"] == ELF_MACHINE_AARCH64
                and MIN_SIZE <= info["size"] <= MAX_SIZE
                and i + info["size"] <= len(data)):
            res.append(info)
    return res


def match_candidate(data: bytes, candidates, target_sha: str):
    """Перебирает длину base..base+MAX_EXTRA и возвращает совпавшего кандидата."""
    mv = memoryview(data)
    # Чаще всего вшитый демон — последний ELF, поэтому идём с конца.
    for cand in reversed(candidates):
        off = cand["off"]
        base = cand["size"]
        for extra in range(0, MAX_EXTRA + 1):
            length = base + extra
            if off + length > len(data):
                break
            digest = hashlib.sha256(mv[off:off + length]).hexdigest()
            if digest == target_sha:
                return {"off": off, "base": base, "length": length, "sha256": digest}
        print("  кандидат off=%d: совпадения нет" % off)
    return None


def main() -> int:
    ap = argparse.ArgumentParser(
        description="Извлечь вшитый демон opencode-pty из бинаря server/opencode.")
    ap.add_argument(
        "--binary",
        default=str(ROOT / "app" / "assets" / "runtime" / "arm64-v8a" / "server" / "opencode"),
        help="путь к бинарю opencode (по умолчанию app/assets/.../server/opencode)")
    ap.add_argument(
        "--out",
        default=None,
        help="куда сохранить демон (по умолчанию _work/stage0/opencode-pty-<version>)")
    ap.add_argument(
        "--scan-only", action="store_true",
        help="только найти и напечатать параметры, не писать файл")
    args = ap.parse_args()

    binary = Path(args.binary)
    if not binary.is_file():
        print("ОШИБКА: бинарь не найден:", binary, file=sys.stderr)
        return 2

    data = binary.read_bytes()
    print("binary:", binary)
    print("binary size:", len(data))

    meta = find_metadata(data)
    if not meta:
        print("ОШИБКА: не найдена bunfs-запись /$bunfs/root/opencode-pty-*", file=sys.stderr)
        return 3
    print("bunfs path: %s" % meta["path"])
    print("bunfs sha256: %s" % meta["sha256"])
    print("version: %s" % (meta["version"] or "unknown"))

    candidates = scan_elf_candidates(data)
    print("ELF candidates (%d):" % len(candidates))
    for c in candidates:
        print("  off=%d size=%d type=%d" % (c["off"], c["size"], c["type"]))
    if not candidates:
        print("ОШИБКА: ELF-кандидаты не найдены", file=sys.stderr)
        return 4

    matched = match_candidate(data, candidates, meta["sha256"])
    if not matched:
        print("ОШИБКА: ни один ELF-кандидат не совпал по sha256", file=sys.stderr)
        return 5

    print("matched offset:", matched["off"])
    print("computed size (base):", matched["base"])
    print("real length:", matched["length"])
    print("sha256:", matched["sha256"])
    print("version:", meta["version"] or "unknown")

    if args.scan_only:
        print("scan-only: файл не записан")
        return 0

    if args.out:
        out = Path(args.out)
    else:
        version = meta["version"] or "unknown"
        out = default_stage0() / ("opencode-pty-%s" % version)
    out.parent.mkdir(parents=True, exist_ok=True)
    blob = data[matched["off"]:matched["off"] + matched["length"]]
    out.write_bytes(blob)
    print("written:", out, len(blob))
    print("head:", blob[:4].hex(), "tail:", blob[-8:].hex())
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
