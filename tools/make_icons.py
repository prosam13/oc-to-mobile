#!/usr/bin/env python3
"""Launcher-иконки OC to mobile: масштабирование готового PNG под все плотности.

Источник — картинка, путь к которой передан аргументом, либо image_edited.png
в корне репозитория. Иконка используется «как есть»: никаких adaptive-слоёв,
фонов и перерисовки, только ресайз.

Запуск: python tools/make_icons.py [путь-к-картинке]
"""

import os
import sys

from PIL import Image

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "res")
SOURCE = os.path.join(ROOT, "image_edited.png")

SIZES = {
    "mipmap-mdpi": 48,
    "mipmap-hdpi": 72,
    "mipmap-xhdpi": 96,
    "mipmap-xxhdpi": 144,
    "mipmap-xxxhdpi": 192,
}


def main() -> None:
    source = sys.argv[1] if len(sys.argv) > 1 else SOURCE
    if not os.path.isfile(source):
        raise SystemExit(f"не найдена картинка: {source}")
    src = Image.open(source).convert("RGBA")
    for folder, size in SIZES.items():
        out_dir = os.path.join(RES, folder)
        os.makedirs(out_dir, exist_ok=True)
        out = os.path.join(out_dir, "ic_launcher.png")
        src.resize((size, size), Image.LANCZOS).save(out, "PNG", optimize=True)
        print(f"{out}  {size}x{size}")


if __name__ == "__main__":
    main()
