#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Compose the Kobo sleep screen: illustration + crisp caption text.

Usage: make-screensaver.py ART FONT OUT [--title 已休眠] [--sub 按电源键唤醒]
The output is exactly 1264x1680 (Libra Colour panel) so the bridge can draw it 1:1.
"""
import sys
from PIL import Image, ImageDraw, ImageFont

W, H = 1264, 1680
INK = (30, 33, 38)
DOTS = ["#1A6DB5", "#007568", "#B57400", "#A32E6B", "#2E7D4F"]


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    opts = {a.split("=")[0]: a.split("=")[1] for a in sys.argv[1:] if a.startswith("--") and "=" in a}
    if len(args) < 3:
        sys.exit(__doc__)
    art_path, font_path, out = args[0], args[1], args[2]
    title = opts.get("--title", "已休眠")
    sub = opts.get("--sub", "按电源键唤醒")

    art = Image.open(art_path).convert("RGB")
    # cover-crop to the panel
    s = max(W / art.width, H / art.height)
    art = art.resize((round(art.width * s), round(art.height * s)), Image.LANCZOS)
    left = (art.width - W) // 2
    top = (art.height - H) // 2
    img = art.crop((left, top, left + W, top + H))
    d = ImageDraw.Draw(img)

    f_title = ImageFont.truetype(font_path, 96)
    f_sub = ImageFont.truetype(font_path, 38)
    cy = int(H * 0.72)

    def center(text, font, y, fill=INK):
        box = d.textbbox((0, 0), text, font=font)
        x = (W - (box[2] - box[0])) / 2 - box[0]
        d.text((x, y - box[1]), text, font=font, fill=fill)

    center(title, f_title, cy)
    center(sub, f_sub, cy + 150, (70, 74, 80))

    # five-dot accent under the caption
    r = 9
    gap = 34
    total = len(DOTS) * gap
    x0 = (W - total) / 2 + gap / 2
    dy = cy + 236
    for i, col in enumerate(DOTS):
        cx = x0 + i * gap
        d.ellipse((cx - r, dy - r, cx + r, dy + r), fill=col)

    img.save(out, optimize=True)
    print(f"{out}: {img.width}x{img.height}")


if __name__ == "__main__":
    main()
