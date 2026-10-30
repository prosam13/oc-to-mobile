#!/usr/bin/env python3
"""Генерация launcher-иконок OC to mobile (заглушка до брендинга на Этапе 7)."""

import os
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "res")
SIZES = {
    "mipmap-mdpi": 48,
    "mipmap-hdpi": 72,
    "mipmap-xhdpi": 96,
    "mipmap-xxhdpi": 144,
    "mipmap-xxxhdpi": 192,
}

BG = (22, 27, 34, 255)       # #161b22
FG = (88, 166, 255, 255)     # #58a6ff
FONT_CANDIDATES = [
    r"C:\Windows\Fonts\seguisb.ttf",
    r"C:\Windows\Fonts\segoeuib.ttf",
    r"C:\Windows\Fonts\arialbd.ttf",
]


def font(size):
    for path in FONT_CANDIDATES:
        if os.path.isfile(path):
            return ImageFont.truetype(path, size)
    return ImageFont.load_default()


def make(size):
    scale = 8
    s = size * scale
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    radius = int(s * 0.22)
    d.rounded_rectangle([0, 0, s - 1, s - 1], radius=radius, fill=BG, outline=(33, 38, 45, 255), width=max(1, s // 64))
    f = font(int(s * 0.42))
    text = "OC"
    box = d.textbbox((0, 0), text, font=f)
    tw, th = box[2] - box[0], box[3] - box[1]
    d.text(((s - tw) / 2 - box[0], (s - th) / 2 - box[1]), text, font=f, fill=FG)
    return img.resize((size, size), Image.LANCZOS)


def make_foreground(size):
    """Адаптивная иконка: холст 108dp, содержимое внутри безопасной зоны 66dp."""
    scale = 8
    s = size * scale
    img = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    f = font(int(s * 0.28))
    text = "OC"
    box = d.textbbox((0, 0), text, font=f)
    tw, th = box[2] - box[0], box[3] - box[1]
    d.text(((s - tw) / 2 - box[0], (s - th) / 2 - box[1]), text, font=f, fill=FG)
    return img.resize((size, size), Image.LANCZOS)


# Адаптивная иконка задаётся в dp: 108dp холст, из них 72dp видимы.
ADAPTIVE = {
    "mipmap-mdpi": 108,
    "mipmap-hdpi": 162,
    "mipmap-xhdpi": 216,
    "mipmap-xxhdpi": 324,
    "mipmap-xxxhdpi": 432,
}


def main():
    for folder, size in SIZES.items():
        out_dir = os.path.join(RES, folder)
        os.makedirs(out_dir, exist_ok=True)
        out = os.path.join(out_dir, "ic_launcher.png")
        make(size).save(out, "PNG")
        print(f"{out}  {size}x{size}")
        fg = os.path.join(out_dir, "ic_launcher_foreground.png")
        make_foreground(ADAPTIVE[folder]).save(fg, "PNG")
        print(f"{fg}  {ADAPTIVE[folder]}x{ADAPTIVE[folder]}")


if __name__ == "__main__":
    main()
