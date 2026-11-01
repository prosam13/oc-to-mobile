#!/usr/bin/env python3
"""Иконки OC to mobile из одной картинки.

Источник — картинка, путь к которой передан аргументом, либо image_edited.png
в корне репозитория. Иконка используется «как есть»: никаких adaptive-слоёв,
фонов и перерисовки, только ресайз.

Что делается:
  1. app/res/mipmap-*/ic_launcher.png — иконка приложения для всех плотностей;
  2. app/assets/icon.png — та же иконка для стартового экрана (WebView);
  3. app/res/drawable-*/ic_stat_logo.png — белый силуэт из альфа-канала
     для строки состояния: Android рисует маленькую иконку уведомления
     только как трафарет, цветная картинка там превратилась бы в серое пятно.

Запуск: python tools/make_icons.py [путь-к-картинке]
"""

import os
import sys

from PIL import Image

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "res")
ASSETS = os.path.join(ROOT, "app", "assets")
SOURCE = os.path.join(ROOT, "image_edited.png")

# Плотность экрана -> размер иконки приложения (как у обычных launcher-иконок).
SIZES = {
    "mipmap-mdpi": 48,
    "mipmap-hdpi": 72,
    "mipmap-xhdpi": 96,
    "mipmap-xxhdpi": 144,
    "mipmap-xxxhdpi": 192,
}

# Плотность экрана -> размер иконки в строке состояния (24dp).
STAT_SIZES = {
    "drawable-mdpi": 24,
    "drawable-hdpi": 36,
    "drawable-xhdpi": 48,
    "drawable-xxhdpi": 72,
    "drawable-xxxhdpi": 96,
}


def white_silhouette(src: Image.Image, size: int) -> Image.Image:
    """Белый трафарет по альфа-каналу картинки — формат иконки статус-бара."""
    alpha = src.getchannel("A").resize((size, size), Image.LANCZOS)
    out = Image.new("RGBA", (size, size), (255, 255, 255, 0))
    out.putalpha(alpha)
    return out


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

    os.makedirs(ASSETS, exist_ok=True)
    out = os.path.join(ASSETS, "icon.png")
    src.resize((192, 192), Image.LANCZOS).save(out, "PNG", optimize=True)
    print(f"{out}  192x192")

    for folder, size in STAT_SIZES.items():
        out_dir = os.path.join(RES, folder)
        os.makedirs(out_dir, exist_ok=True)
        out = os.path.join(out_dir, "ic_stat_logo.png")
        white_silhouette(src, size).save(out, "PNG", optimize=True)
        print(f"{out}  {size}x{size}")


if __name__ == "__main__":
    main()
