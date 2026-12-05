#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Публикация релиза APK в оба репозитория через gh.

Что делает:

  1. копирует APK в build/OC-to-Mobile-<version>.apk;
  2. для каждого репозитория вызывает:
        gh release create v<version> <asset>
            --repo <owner/repo>
            --title "OC to Mobile <version>"
            --notes-file <notes.md>
            --latest

Репозитории по умолчанию: prosam13/opencode_android и prosam13/oc-to-mobile.
Только стандартная библиотека Python + gh CLI.
"""

import argparse
import shutil
import subprocess
import sys
from pathlib import Path

sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_REPOS = ["prosam13/opencode_android", "prosam13/oc-to-mobile"]


def main() -> int:
    ap = argparse.ArgumentParser(description="Опубликовать релиз APK через gh.")
    ap.add_argument("--version", required=True, help="версия без префикса v, напр. 0.3.54")
    ap.add_argument("--apk", required=True, help="путь к собранному APK")
    ap.add_argument("--notes", required=True, help="путь к .md с текстом релиза")
    ap.add_argument("--repos", nargs="+", default=DEFAULT_REPOS,
                    help="список owner/repo (по умолчанию оба)")
    ap.add_argument("--title", default=None,
                    help='заголовок релиза (по умолчанию "OC to Mobile <version>")')
    ap.add_argument("--no-latest", action="store_true",
                    help="не помечать релиз как latest")
    args = ap.parse_args()

    apk = Path(args.apk)
    notes = Path(args.notes)
    if not apk.is_file():
        print("ОШИБКА: APK не найден:", apk, file=sys.stderr)
        return 2
    if not notes.is_file():
        print("ОШИБКА: файл notes не найден:", notes, file=sys.stderr)
        return 2

    version = args.version
    tag = "v%s" % version
    title = args.title or ("OC to Mobile %s" % version)

    build_dir = ROOT / "build"
    build_dir.mkdir(parents=True, exist_ok=True)
    asset = build_dir / ("OC-to-Mobile-%s.apk" % version)
    shutil.copy2(apk, asset)
    print("asset:", asset, asset.stat().st_size)

    failures = 0
    for repo in args.repos:
        cmd = ["gh", "release", "create", tag, str(asset),
               "--repo", repo,
               "--title", title,
               "--notes-file", str(notes)]
        if not args.no_latest:
            cmd.append("--latest")
        print("->", " ".join(cmd))
        proc = subprocess.run(cmd)
        if proc.returncode == 0:
            print("OK:", repo, tag)
        else:
            failures += 1
            print("ОШИБКА: не удалось опубликовать в", repo, file=sys.stderr)

    return 1 if failures else 0


if __name__ == "__main__":
    raise SystemExit(main())
